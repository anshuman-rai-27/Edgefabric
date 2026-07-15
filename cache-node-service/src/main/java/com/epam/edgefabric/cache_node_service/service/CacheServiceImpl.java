package com.epam.edgefabric.cache_node_service.service;

import com.epam.edgefabric.cache_node_service.dto.LoadBalancerRequest;
import com.epam.edgefabric.cache_node_service.dto.WriteDecision;
import com.epam.edgefabric.cache_node_service.enums.CacheWriteResult;
import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.service.eviction.EvictionStrategy;
import com.epam.edgefabric.cache_node_service.service.event.CacheEventPublisher;
import com.epam.edgefabric.cache_node_service.service.read.CacheReadPolicy;
import com.epam.edgefabric.cache_node_service.service.store.CacheStore;
import com.epam.edgefabric.cache_node_service.service.ttl.TTLService;
import com.epam.edgefabric.cache_node_service.service.write.CacheWritePolicy;
import com.epam.edgefabric.cache_node_service.util.TimeProvider;
import com.epam.edgefabric.cache_node_service.validation.KeyValidator;
import com.epam.edgefabric.cache_node_service.service.wal.WalManager;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

@Service
public class CacheServiceImpl implements CacheService {

    private final CacheStore cacheStore;
    private final CacheEventPublisher eventPublisher;
    private final TimeProvider timeProvider;
    private final CacheWritePolicy writePolicy;
    private final CacheReadPolicy readPolicy;
    private final EvictionStrategy evictionStrategy;
    private final TTLService ttlService;
    private final WalManager walManager;
    private final Counter hitCounter;
    private final Counter missCounter;
    private final Counter createdCounter;
    private final Counter updatedCounter;
    private final Counter conflictCounter;
    private final Counter idempotentCounter;
    private final Timer cacheReadTimer;
    private final Timer cacheWriteTimer;
    private static final Logger logger = LoggerFactory.getLogger(CacheServiceImpl.class);
    private static final String METRIC_CACHE_OPS = "cache_operations_total";
    private static final String TAG_OPERATION    = "operation";
    private static final String TAG_RESULT       = "result";
    private static final String OP_WRITE         = "write";

    /**
     * Spring-managed constructor — all beans injected.
     */
    @Autowired
    public CacheServiceImpl(
            CacheStore cacheStore,
            CacheEventPublisher eventPublisher,
            TTLService ttlService,
            EvictionStrategy evictionStrategy,
            CacheWritePolicy writePolicy,
            CacheReadPolicy readPolicy,
            WalManager walManager,
            MeterRegistry meterRegistry,
            @Value("${cache.max-capacity:10000}") int maxCapacity) {
        this(cacheStore, eventPublisher, ttlService, evictionStrategy,
                writePolicy, readPolicy, System::currentTimeMillis, walManager, meterRegistry, maxCapacity);
    }

    /**
     * Full constructor — everything explicit. Used by tests and the Spring-managed constructor.
     * Delegates to the capacity-aware constructor with the default max-capacity value.
     */
    public CacheServiceImpl(
            CacheStore cacheStore,
            CacheEventPublisher eventPublisher,
            TTLService ttlService,
            EvictionStrategy evictionStrategy,
            CacheWritePolicy writePolicy,
            CacheReadPolicy readPolicy,
            TimeProvider timeProvider,
            WalManager walManager,
            MeterRegistry meterRegistry
    ) {
        this(cacheStore, eventPublisher, ttlService, evictionStrategy,
                writePolicy, readPolicy, timeProvider, walManager, meterRegistry, 10000);
    }

    /**
     * Capacity-aware constructor — registers the rebalance_progress Gauge against maxCapacity.
     */
    public CacheServiceImpl(
            CacheStore cacheStore,
            CacheEventPublisher eventPublisher,
            TTLService ttlService,
            EvictionStrategy evictionStrategy,
            CacheWritePolicy writePolicy,
            CacheReadPolicy readPolicy,
            TimeProvider timeProvider,
            WalManager walManager,
            MeterRegistry meterRegistry,
            int maxCapacity
    ) {
        this.cacheStore = Objects.requireNonNull(cacheStore, "CacheStore must not be null");
        this.eventPublisher = Objects.requireNonNull(eventPublisher, "CacheEventPublisher must not be null");
        this.ttlService = Objects.requireNonNull(ttlService, "TTLService must not be null");
        this.evictionStrategy = Objects.requireNonNull(evictionStrategy, "EvictionStrategy must not be null");
        this.writePolicy = Objects.requireNonNull(writePolicy, "CacheWritePolicy must not be null");
        this.readPolicy = Objects.requireNonNull(readPolicy, "CacheReadPolicy must not be null");
        this.timeProvider = timeProvider != null ? timeProvider : System::currentTimeMillis;
        this.walManager = Objects.requireNonNull(walManager, "WalManager must not be null");
        Objects.requireNonNull(meterRegistry, "MeterRegistry must not be null");
        this.hitCounter        = meterRegistry.counter(METRIC_CACHE_OPS, TAG_OPERATION, "read",    TAG_RESULT, "hit");
        this.missCounter       = meterRegistry.counter(METRIC_CACHE_OPS, TAG_OPERATION, "read",    TAG_RESULT, "miss");
        this.createdCounter    = meterRegistry.counter(METRIC_CACHE_OPS, TAG_OPERATION, OP_WRITE,  TAG_RESULT, "created");
        this.updatedCounter    = meterRegistry.counter(METRIC_CACHE_OPS, TAG_OPERATION, OP_WRITE,  TAG_RESULT, "updated");
        this.conflictCounter   = meterRegistry.counter(METRIC_CACHE_OPS, TAG_OPERATION, OP_WRITE,  TAG_RESULT, "conflict");
        this.idempotentCounter = meterRegistry.counter(METRIC_CACHE_OPS, TAG_OPERATION, OP_WRITE,  TAG_RESULT, "idempotent");
        this.cacheReadTimer    = meterRegistry.timer("cache_read_duration_seconds");
        this.cacheWriteTimer   = meterRegistry.timer("cache_write_duration_seconds");
        Gauge.builder("rebalance_progress", this.cacheStore, store -> {
                    double size = store.size();
                    return Math.min(size / maxCapacity, 1.0);
                })
                .description("Cache fill ratio (0=empty, 1=full)")
                .register(meterRegistry);
        logger.info("CacheServiceImpl initialized");
    }

    // ── Read ────────────────────────────────────────────────────────────

    @Override
    public Optional<CacheEntry> read(String key) throws InterruptedException {
        Timer.Sample sample = Timer.start();
        try {
            KeyValidator.validateKey(key);
            Optional<CacheEntry> beforeRead = cacheStore.get(key);
            Optional<CacheEntry> result = readPolicy.read(key, cacheStore, e -> !e.isExpired(timeProvider));
            if (result.isPresent()) {
                evictionStrategy.access(key);
                hitCounter.increment();
            } else {
                if (beforeRead.isPresent() && !cacheStore.containsKey(key)) {
                    evictionStrategy.remove(key);
                }
                missCounter.increment();
            }
            return result;
        } finally {
            sample.stop(cacheReadTimer);
        }
    }

    // ── Write ───────────────────────────────────────────────────────────

    @Override
    public CacheWriteResult write(String key, LoadBalancerRequest request) throws InterruptedException {
        Timer.Sample sample = Timer.start();
        try {
            KeyValidator.validateKey(key);
            Objects.requireNonNull(request, "LoadBalancerRequest must not be null");

            Optional<CacheEntry> existing = cacheStore.get(key);
            WriteDecision decision = writePolicy.evaluate(existing, request);

            if (decision.shouldPersist()) {
                CacheEntry newEntry = new CacheEntry.Builder()
                        .key(key)
                        .value(request.getData())
                        .contentType(request.getContentType())
                        .version(request.getVersion())
                        .ttl(request.getCustomTTL())
                        .timeProvider(timeProvider)
                        .build();
                // WAL integration: log before updating cache
                try {
                    walManager.logPut(key, request.getData(), request.getContentType(), request.getVersion(), request.getCustomTTL());
                } catch (IOException | IllegalStateException e) {
                    // Sonar: Only rethrow, do not log here (S2139)
                    throw new WalWriteException("WAL write failed for key '" + key + "': " + e.getMessage(), e);
                }
                saveAndNotify(key, newEntry);

                if (decision.getResult() == CacheWriteResult.CONFLICT) {
                    logger.warn("Cache CONFLICT (last-writer-wins): key='{}', version={}, reason={}",
                            key, newEntry.getVersion(), decision.getReason());
                } else {
                    logger.debug("Cache {}: key='{}', version={}, expiresAt={}, ttl={}ms",
                            decision.getType(), key, newEntry.getVersion(), newEntry.getExpiresAt(), newEntry.getTtl());
                }
            } else {
                logger.debug("Cache write skipped: key='{}', reason={}", key, decision.getReason());
            }

            switch (decision.getResult()) {
                case CREATED    -> createdCounter.increment();
                case UPDATED    -> updatedCounter.increment();
                case CONFLICT   -> conflictCounter.increment();
                case IDEMPOTENT -> idempotentCounter.increment();
            }
            return decision.getResult();
        } finally {
            sample.stop(cacheWriteTimer);
        }
    }

    // ── Internals ───────────────────────────────────────────────────────

    private void saveAndNotify(String key, CacheEntry newEntry) {
        cacheStore.put(key, newEntry);
        evictionStrategy.insert(key, newEntry);
        ttlService.register(key, newEntry.getExpiresAt());
        eventPublisher.publishChange(key, newEntry);
    }

    @Override
    public Map<String, CacheEntry> getStore() {
        return cacheStore.getAll();
    }

    // Dedicated exception for WAL write failures
    public static class WalWriteException extends RuntimeException {
        public WalWriteException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
