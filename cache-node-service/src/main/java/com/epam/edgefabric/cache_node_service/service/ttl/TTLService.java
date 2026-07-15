package com.epam.edgefabric.cache_node_service.service.ttl;

import com.epam.edgefabric.cache_node_service.service.event.CacheEventPublisher;
import com.epam.edgefabric.cache_node_service.service.eviction.EvictionStrategy;
import com.epam.edgefabric.cache_node_service.service.store.CacheStore;
import com.epam.edgefabric.cache_node_service.util.TimeProvider;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

@Service
public class TTLService {

    private static final Logger logger = LoggerFactory.getLogger(TTLService.class);

    private final CacheStore cacheStore;
    private final TTLBucketManager bucketManager;
    private final CacheEventPublisher eventPublisher;
    private final EvictionStrategy evictionStrategy;
    private final AtomicLong totalExpiredCount = new AtomicLong(0);
    private final TimeProvider timeProvider;
    private final AtomicLong tickCount = new AtomicLong(0);
    private final Counter ttlEvictionCounter;
    private final Counter ttlExpiredTotalCounter;

    public TTLService(
            CacheStore cacheStore,
            TTLBucketManager bucketManager,
            CacheEventPublisher eventPublisher,
            EvictionStrategy evictionStrategy,
            TimeProvider timeProvider,
            MeterRegistry meterRegistry) {
        this.cacheStore = Objects.requireNonNull(cacheStore, "Store must not be null");
        this.bucketManager = Objects.requireNonNull(bucketManager, "BucketManager must not be null");
        this.eventPublisher = Objects.requireNonNull(eventPublisher, "CacheEventPublisher must not be null");
        this.evictionStrategy = Objects.requireNonNull(evictionStrategy, "EvictionStrategy must not be null");
        this.timeProvider = timeProvider != null ? timeProvider : System::currentTimeMillis;
        Objects.requireNonNull(meterRegistry, "MeterRegistry must not be null");
        this.ttlEvictionCounter = meterRegistry.counter("cache_evictions_total", "reason", "ttl");
        this.ttlExpiredTotalCounter = meterRegistry.counter("cache_ttl_expired_total");
        logger.info("TTLService created - Scheduler will run every 10 seconds");
    }

    @Scheduled(fixedRate = 10000)
    public void processExpiredEntries() {
        try {
            long tick = tickCount.incrementAndGet();
            long currentTime = timeProvider.now();

            logger.debug("TTL Check #{} - Checking for expired entries...", tick);

            Set<String> expiredKeys = bucketManager.collectExpired(currentTime);

            if (expiredKeys.isEmpty()) {
                logger.debug("TTL Check #{} - No expired keys found. Store size: {}", tick, cacheStore.size());
                return;
            }

            long removedCount = expiredKeys.stream()
                .filter(key -> {
                    if (cacheStore.get(key).isPresent()) {
                        cacheStore.remove(key);
                        evictionStrategy.remove(key);  // Keep LRU in sync
                        return true;
                    }
                    return false;
                })
                .count();

            if (removedCount > 0) {
                totalExpiredCount.addAndGet(removedCount);
                ttlEvictionCounter.increment(removedCount);
                ttlExpiredTotalCounter.increment(removedCount);
                eventPublisher.publishRemovals(expiredKeys);
                logger.debug("TTL Check #{} - Removed {} entries. Store size: {}", tick, removedCount, cacheStore.size());
            }
        } catch (Exception e) {
            logger.error("An error occurred during TTL processing: ", e);
        }
    }

    public void register(String key, long expiresAt) {
        bucketManager.register(key, expiresAt);
        logger.debug("Registered key='{}' for expiration at {}", key, expiresAt);
    }

    public void unregister(String key, long expiresAt) {
        bucketManager.unregister(key, expiresAt);
        logger.debug("Unregistered key='{}' from expiration", key);
    }

    public long getTotalExpiredCount() {
        return totalExpiredCount.get();
    }


}