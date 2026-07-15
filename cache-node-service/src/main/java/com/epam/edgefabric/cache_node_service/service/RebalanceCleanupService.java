package com.epam.edgefabric.cache_node_service.service;

import com.epam.edgefabric.cache_node_service.metrics.CleanupMetrics;
import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.service.store.CacheStore;
import com.epam.edgefabric.cache_node_service.service.wal.WalManager;
import com.epam.edgefabric.cache_node_service.util.HashRangeUtils;
import com.epam.edgefabric.hashing.Hashing;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Deferred cleanup of orphaned keys after rebalance migration.
 *
 * <p>When the rebalance service acknowledges that a hash range has been migrated
 * to a new owner, the range is queued for cleanup after a configurable delay
 * ({@code rebalance.cleanup-delay-seconds}, default 300s). This safety window
 * ensures the migration fully succeeded before any keys are removed.
 *
 * <p>A periodic sweep ({@code rebalance.cleanup-sweep-interval-ms}, default 60s)
 * collects all eligible ranges and removes matching keys in a single store pass.
 *
 * <p>If the node restarts before cleanup completes, the pending ranges are lost —
 * orphaned keys are then cleaned up naturally by TTL expiry and LRU eviction.
 * The first sweep after startup logs a warning when the queue is empty so operators
 * can distinguish a lost-state restart from a node that never saw a rebalance.
 */
@Service
@Slf4j
public class RebalanceCleanupService {

    private final CacheStore cacheStore;
    private final Hashing hashing;
    private final CleanupMetrics cleanupMetrics;
    private final WalManager walManager;
    private final long cleanupDelaySeconds;

    private final ConcurrentLinkedQueue<AckedRange> pendingCleanups = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean firstSweepDone = new AtomicBoolean(false);

    public RebalanceCleanupService(
            CacheStore cacheStore,
            Hashing hashing,
            CleanupMetrics cleanupMetrics,
            WalManager walManager,
            @Value("${rebalance.cleanup-delay-seconds:300}") long cleanupDelaySeconds) {
        this.cacheStore = cacheStore;
        this.hashing = hashing;
        this.cleanupMetrics = cleanupMetrics;
        this.walManager = walManager;
        this.cleanupDelaySeconds = cleanupDelaySeconds;
    }

    /**
     * Queues a migrated hash range for deferred cleanup.
     * Called by the ack endpoint after the rebalance service confirms migration.
     */
    public void scheduleCleanup(long rangeStart, long rangeEnd) {
        Instant eligibleAt = Instant.now().plusSeconds(cleanupDelaySeconds);
        pendingCleanups.add(new AckedRange(rangeStart, rangeEnd, eligibleAt));
        log.info("Scheduled cleanup for range [{}, {}) at {}", rangeStart, rangeEnd, eligibleAt);
    }

    /**
     * Periodic sweep — collects all eligible ranges, then removes orphaned keys in
     * a single pass over the store (avoids O(N*R) full-store scans).
     */
    @Scheduled(fixedRateString = "${rebalance.cleanup-sweep-interval-ms:60000}")
    public void sweep() {
        if (pendingCleanups.isEmpty()) {
            if (firstSweepDone.compareAndSet(false, true)) {
                log.warn("First cleanup sweep found zero pending ranges — either no rebalance has occurred "
                        + "since startup, or pending state was lost on crash. "
                        + "Orphaned keys (if any) will be reclaimed by TTL/LRU eviction.");
            }
            return;
        }
        firstSweepDone.set(true);

        Instant now = Instant.now();
        List<AckedRange> eligible = new ArrayList<>();
        AckedRange head;
        while ((head = pendingCleanups.peek()) != null && !now.isBefore(head.eligibleAt())) {
            AckedRange polled = pendingCleanups.poll();
            if (polled != null) {
                eligible.add(polled);
            }
        }

        if (eligible.isEmpty()) {
            return;
        }

        int totalRemoved = cleanupRanges(eligible);
        log.info("Cleanup sweep complete: removed {} orphaned keys across {} ranges, {} ranges still pending",
                totalRemoved, eligible.size(), pendingCleanups.size());
    }

    /**
     * Single store pass across all eligible ranges.
     * Logs the key-movement ratio so the <= 10% AC can be verified in operation.
     */
    private int cleanupRanges(List<AckedRange> ranges) {
        Map<String, CacheEntry> snapshot = cacheStore.getAll();
        int totalBefore = snapshot.size();

        List<String> keysToRemove = snapshot.keySet().stream()
                .filter(key -> {
                    long keyHash = Integer.toUnsignedLong(hashing.hash(key));
                    return ranges.stream().anyMatch(r -> HashRangeUtils.isInRange(keyHash, r.rangeStart(), r.rangeEnd()));
                })
                .toList();

        keysToRemove.forEach(key -> {
            // Log DELETE to WAL BEFORE removing from store.
            // Without this, a node restart after cleanup replays the WAL and
            // resurrects already-migrated keys as ghost copies.
            try {
                walManager.logDelete(key);
            } catch (IOException e) {
                log.warn("Failed to log DELETE to WAL for key '{}' during cleanup: {}", key, e.getMessage());
            }
            cacheStore.remove(key);
        });

        cleanupMetrics.recordSweep(keysToRemove.size(), totalBefore);

        if (totalBefore > 0) {
            String pct = String.format("%.1f", keysToRemove.size() * 100.0 / totalBefore);
            log.info("Key-movement ratio: {}/{} keys removed ({}%) across {} range(s) "
                    + "[metric: rebalance_cleanup_key_movement_ratio={}]",
                    keysToRemove.size(), totalBefore, pct, ranges.size(),
                    String.format("%.4f", (double) keysToRemove.size() / totalBefore));
        }

        return keysToRemove.size();
    }

    /** Visible for testing. */
    public int getPendingCleanupCount() {
        return pendingCleanups.size();
    }

    record AckedRange(long rangeStart, long rangeEnd, Instant eligibleAt) {}
}
