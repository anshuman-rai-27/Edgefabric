package com.epam.edgefabric.cache_node_service.service.eviction.lru;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.model.lru.DoublyLinkedList;
import com.epam.edgefabric.cache_node_service.model.lru.Node;
import com.epam.edgefabric.cache_node_service.service.eviction.EvictionStrategy;
import com.epam.edgefabric.cache_node_service.service.store.CacheStore;
import com.epam.edgefabric.cache_node_service.service.ttl.TTLRegistry;
import com.epam.edgefabric.cache_node_service.util.TimeProvider;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

public class LRUEvictionStrategy implements EvictionStrategy {
    private static final Logger logger = LoggerFactory.getLogger(LRUEvictionStrategy.class);

    private final int maxDrain;

    private final ConcurrentHashMap<String, Node> nodeIndex = new ConcurrentHashMap<>();
    private final DoublyLinkedList lruList = new DoublyLinkedList();
    private final AtomicLong currentSize = new AtomicLong(0);
    private final long evictionThreshold;

    // Buffer for GET access promotions (unchanged from before)
    private final ConcurrentLinkedQueue<String> accessBuffer = new ConcurrentLinkedQueue<>();

    // Buffer for PUT insert/update promotions — new.
    // Stores Node references directly so the drain task can call addToHead/moveToHead
    // without a second nodeIndex lookup.
    private final ConcurrentLinkedQueue<Node> insertBuffer = new ConcurrentLinkedQueue<>();

    private final ReentrantLock listLock = new ReentrantLock();

    private final CacheStore store;
    private final TTLRegistry ttlRegistry;
    private final TimeProvider timeProvider;
    private final Counter lruEvictionCounter;

    // Delegates with "default" node_id (test/legacy use)
    public LRUEvictionStrategy(
            CacheStore store,
            int maxDrain,
            double evictionRatio,
            TTLRegistry ttlRegistry,
            TimeProvider timeProvider,
            MeterRegistry meterRegistry) {
        this(store, maxDrain, evictionRatio, ttlRegistry, timeProvider, meterRegistry, "default");
    }

    public LRUEvictionStrategy(
            CacheStore store,
            int maxDrain,
            double evictionRatio,
            TTLRegistry ttlRegistry,
            TimeProvider timeProvider,
            MeterRegistry meterRegistry,
            String nodeId) {

        this.store = Objects.requireNonNull(store, "Store must not be null");
        this.maxDrain = maxDrain;
        this.ttlRegistry = ttlRegistry;
        this.timeProvider = timeProvider != null ? timeProvider : System::currentTimeMillis;

        long heap = Runtime.getRuntime().maxMemory();
        this.evictionThreshold = (long) (heap * evictionRatio);

        Objects.requireNonNull(meterRegistry, "MeterRegistry must not be null");
        this.lruEvictionCounter = meterRegistry.counter("cache_evictions_total", "reason", "lru");
        Gauge.builder("cache_store_bytes", currentSize, AtomicLong::get)
                .tag("node_id", nodeId != null ? nodeId : "default")
                .register(meterRegistry);

        logger.info("LRUService initialized: heap={}MB, threshold={}MB, ratio={}, maxDrain={}",
                heap / 1024 / 1024,
                evictionThreshold / 1024 / 1024,
                evictionRatio,
                maxDrain);
    }

    // ── Unchanged ───────────────────────────────────────────────────────────

    @Override
    public void access(String key) {
        if (key == null) return;
        accessBuffer.offer(key);
    }

    // ── Lock-free PUT hot path ───────────────────────────────────────────────

    /**
     * Replaces the previous lock-acquiring insert() with a fully lock-free hot path.
     * <p>
     * BEFORE: every PUT acquired ReentrantLock → serialised all concurrent writes.
     * AFTER:
     *   1. nodeIndex and currentSize are updated atomically via ConcurrentHashMap.compute()
     *      (per-key stripe lock, not a global lock) and AtomicLong.
     *   2. The actual linked-list mutation (addToHead / moveToHead) is enqueued into
     *      insertBuffer (ConcurrentLinkedQueue, lock-free) and deferred to
     *      processAccessBuffer(), which batches all pending work under ONE listLock
     *      acquisition every ${lru.maintenance.period.ms} (default 20 ms).
     * <p>
     * Correctness:
     *   - nodeIndex is always up-to-date, so size accounting is always consistent.
     *   - LRU list order lags by at most 20 ms — fully acceptable for eviction semantics.
     *   - Eviction is triggered inside processAccessBuffer() after each drain, eliminating
     *     the second inline lock acquisition that existed in the old hot path.
     */
    @Override
    public void insert(String key, CacheEntry entry) {
        if (key == null || entry == null) return;

        long entrySize = entry.estimatedSize();

        // ConcurrentHashMap.compute() gives per-key atomicity with no global lock.
        Node node = nodeIndex.compute(key, (k, existing) -> {
            if (existing != null) {
                // Update: adjust size delta and update the node in-place.
                currentSize.addAndGet(entrySize - existing.getEntrySize());
                existing.setEntrySize(entrySize);
                return existing;    // reuse the same Node object — preserves list pointer stability
            } else {
                // New key: register full size and allocate node.
                currentSize.addAndGet(entrySize);
                return new Node(k, entrySize);
            }
        });

        // Defer linked-list mutation to the background drain task.
        insertBuffer.offer(node);
    }

    // ── Remove — unchanged logic, guard added for pending nodes ────────────

    @Override
    public void remove(String key) {
        if (key == null) return;

        listLock.lock();
        try {
            Node node = nodeIndex.remove(key);
            if (node != null) {
                currentSize.addAndGet(-node.getEntrySize());
                // Guard: a freshly inserted node may still be pending in insertBuffer
                // and not yet linked into lruList. Calling removeNode on an unlinked node
                // would corrupt the list's head/tail pointers.
                // isInList() detects this and skips the removeNode call safely.
                if (isInList(node)) {
                    lruList.removeNode(node);
                }
                // If NOT in list: the node is in insertBuffer. nodeIndex removal is
                // sufficient — processAccessBuffer checks containsKey() before applying
                // and will skip this orphaned node automatically.
            }
        } finally {
            listLock.unlock();
        }
    }

    // ── Eviction — drain pending inserts before walking the list ───────────

    private void evictIfNecessary() {
        if (currentSize.get() <= evictionThreshold) {
            return;
        }

        logger.info("Size threshold exceeded: current={}MB, threshold={}MB - Triggering lazy TTL cleanup",
                currentSize.get() / 1024 / 1024,
                evictionThreshold / 1024 / 1024);

        List<CacheEntry> expiredEntries = new ArrayList<>();
        long currentTime = timeProvider.now();

        listLock.lock();
        try {
            // Flush any pending inserts into lruList BEFORE the eviction walk.
            // Without this, nodes still sitting in insertBuffer would be invisible
            // to the tail-walk, causing the eviction to see a stale/empty list.
            applyPendingInsertsUnderLock();

            Node current = lruList.getTail();

            // Walk from tail (LRU) towards head, collecting expired entries.
            while (current != null && currentSize.get() > evictionThreshold) {
                String evictKey = current.getKey();
                CacheEntry evictEntry = store.get(evictKey).orElse(null);

                if (evictEntry != null && evictEntry.getExpiresAt() <= currentTime) {
                    expiredEntries.add(evictEntry);

                    Node toRemove = current;
                    current = current.getPrev();

                    lruList.removeNode(toRemove);
                    nodeIndex.remove(evictKey);
                    currentSize.addAndGet(-toRemove.getEntrySize());
                } else {
                    current = current.getPrev();
                }
            }
        } finally {
            listLock.unlock();
        }

        // Remove expired entries from store and TTL bucket (outside lock)
        if (!expiredEntries.isEmpty()) {
            for (CacheEntry evictEntry : expiredEntries) {
                String evictKey = evictEntry.getKey();
                store.remove(evictKey);
                if (ttlRegistry != null) {
                    ttlRegistry.unregister(evictKey, evictEntry.getExpiresAt());
                }
            }
            lruEvictionCounter.increment(expiredEntries.size());
            logger.info("Lazy TTL cleanup: removed {} expired entries, new size={}MB",
                    expiredEntries.size(),
                    currentSize.get() / 1024 / 1024);
        } else {
            logger.warn("Size threshold exceeded but no expired entries found! " +
                            "Current size={}MB, threshold={}MB. Consider increasing cache size or reducing TTL.",
                    currentSize.get() / 1024 / 1024,
                    evictionThreshold / 1024 / 1024);
        }
    }

    // ── Scheduled drain — single lock acquisition covers both buffers ───────

    /**
     * Runs every ${lru.maintenance.period.ms} (default: 20 ms).
     * <p>
     * Drains insertBuffer (PUTs) and accessBuffer (GETs) under ONE listLock acquisition
     * instead of one lock acquisition per write on the hot path.
     * <p>
     * Processing order within the lock:
     *   1. Inserts first  — newly written/updated keys promoted to list head.
     *   2. Accesses second — recently read keys promoted to head (an access for a key
     *      that was also written this tick correctly overrides the insert promotion).
     * <p>
     * Eviction threshold is checked once per tick, after the lock is released.
     */
    @Scheduled(fixedRateString = "${lru.maintenance.period.ms:20}")
    void processAccessBuffer() {
        if (insertBuffer.isEmpty() && accessBuffer.isEmpty()) return;

        List<Node> inserts = drainInsertBuffer();
        Set<String> uniqueAccesses = drainAccessBuffer();

        if (inserts.isEmpty() && uniqueAccesses.isEmpty()) return;

        listLock.lock();
        try {
            applyInserts(inserts);
            applyAccesses(uniqueAccesses);
        } finally {
            listLock.unlock();
        }

        if (currentSize.get() > evictionThreshold) {
            evictIfNecessary();
        }
    }

    // ── Private helpers ──────────────────────────────────────────────────────

    /** Polls up to maxDrain nodes from insertBuffer into a list. */
    private List<Node> drainInsertBuffer() {
        List<Node> inserts = new ArrayList<>(Math.min(maxDrain, 256));
        for (int i = 0; i < maxDrain; i++) {
            Node n = insertBuffer.poll();
            if (n == null) break;
            inserts.add(n);
        }
        return inserts;
    }

    /** Polls up to maxDrain keys from accessBuffer, deduplicating into a Set. */
    private Set<String> drainAccessBuffer() {
        Set<String> uniqueAccesses = new HashSet<>();
        for (int i = 0; i < maxDrain; i++) {
            String k = accessBuffer.poll();
            if (k == null) break;
            uniqueAccesses.add(k);
        }
        return uniqueAccesses;
    }

    /**
     * Promotes each buffered insert to the head of lruList.
     * Skips nodes removed from nodeIndex between insert() and this drain.
     * MUST be called while holding {@code listLock}.
     */
    private void applyInserts(List<Node> inserts) {
        for (Node node : inserts) {
            if (!nodeIndex.containsKey(node.getKey())) continue;
            if (isInList(node)) {
                lruList.moveToHead(node);
            } else {
                lruList.addToHead(node);
            }
        }
    }

    /**
     * Promotes each recently accessed key to the head of lruList.
     * MUST be called while holding {@code listLock}.
     */
    private void applyAccesses(Set<String> uniqueAccesses) {
        for (String k : uniqueAccesses) {
            Node node = nodeIndex.get(k);
            if (node != null && isInList(node)) {
                lruList.moveToHead(node);
            }
        }
    }

    /**
     * Returns true if {@code node} is currently linked into lruList.
     * <p>
     * A node that was enqueued via insert() but not yet drained by processAccessBuffer()
     * has prev == null AND next == null AND is not the sole head element.
     * Calling lruList.removeNode() on such a node would corrupt head/tail pointers.
     */
    private boolean isInList(Node node) {
        return node.getPrev() != null
                || node.getNext() != null
                || lruList.getHead() == node;
    }

    /**
     * Drains all pending insertBuffer entries into lruList.
     * MUST be called while holding {@code listLock}.
     * Used by evictIfNecessary() to ensure the list is fully populated before the
     * eviction walk begins.
     */
    private void applyPendingInsertsUnderLock() {
        Node pending;
        while ((pending = insertBuffer.poll()) != null) {
            if (!nodeIndex.containsKey(pending.getKey())) continue;
            if (isInList(pending)) {
                lruList.moveToHead(pending);
            } else {
                lruList.addToHead(pending);
            }
        }
    }
}
