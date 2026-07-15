package com.epam.edgefabric.cache_node_service.service.ttl;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Bucket-based TTL tracking for O(1) operations.
 *
 * Industry-standard approach used by:
 * - Apache Kafka (Timing Wheel)
 * - Netty (HashedWheelTimer)
 * - Linux Kernel (Timer Wheel)
 *
 * How it works:
 * - Groups cache keys by expiration SECOND (not millisecond)
 * - All keys expiring in same second go to same bucket
 * - Enables O(1) register and unregister operations
 *
 * Used internally by TTLService. Not exposed to external clients.
 */
@Component
public class TTLBucketManager implements TTLRegistry {

    private static final Logger logger = LoggerFactory.getLogger(TTLBucketManager.class);
    private final ConcurrentMap<Long, Set<String>> buckets;
    private final long bucketPrecisionMs;

    @Autowired
    public TTLBucketManager(ConcurrentMap<Long, Set<String>> buckets) {
        this.buckets = buckets;
        this.bucketPrecisionMs = 1000L;
        logger.info("TTLBucketManager initialized: precision={}ms", bucketPrecisionMs);
    }

    public TTLBucketManager(long bucketPrecisionMs) {
        this.buckets = new ConcurrentHashMap<>();
        this.bucketPrecisionMs = bucketPrecisionMs;
        logger.info("TTLBucketManager initialized: precision={}ms", bucketPrecisionMs);
    }

    public void register(String key, long expiresAt) {
        long keyBucket = toBucket(expiresAt);

        buckets.computeIfAbsent(keyBucket, k -> ConcurrentHashMap.newKeySet()).add(key);

        logger.debug("Registered: key='{}', bucket={}, expiresAt={}", key, keyBucket, expiresAt);
    }

    public void unregister(String key, long expiresAt) {
        long keyBucket = toBucket(expiresAt);

        Optional.ofNullable(buckets.get(keyBucket))
                .filter(keys -> keys.remove(key))
                .ifPresent(keys -> {
                    logger.debug("Unregistered: key='{}', bucket={}", key, keyBucket);
                    Optional.of(keys)
                            .filter(Set::isEmpty)
                            .ifPresent(empty -> {
                                buckets.remove(keyBucket, empty);
                                logger.trace("Removed empty bucket: {}", keyBucket);
                            });
                });
    }

    public synchronized Set<String> collectExpired(long currentTimeMs) {
        long currentBucket = toBucket(currentTimeMs);
        Set<String> expiredKeys = new HashSet<>();

        buckets.entrySet().removeIf(entry -> {
            long bucket = entry.getKey();

            if (bucket <= currentBucket) {
                Set<String> keys = entry.getValue();

                if (keys != null && !keys.isEmpty()) {
                    expiredKeys.addAll(keys);
                    logger.debug("Expired bucket {}: {} keys", bucket, keys.size());
                }

                return true;
            }

            return false;
        });

        if (!expiredKeys.isEmpty()) {
            logger.debug("Total expired keys collected: {}", expiredKeys.size());
        }

        return expiredKeys;
    }

    private long toBucket(long timestampMs) {
        return timestampMs / bucketPrecisionMs;
    }
}