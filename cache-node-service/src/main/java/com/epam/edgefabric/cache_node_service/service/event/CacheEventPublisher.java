package com.epam.edgefabric.cache_node_service.service.event;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;

import java.util.Map;

/**
 * Abstraction for publishing cache state changes.
 * Supports both delta events (single key change) and full snapshots.
 * Delta events are preferred on the hot path for performance;
 * snapshots are used for bulk operations (e.g., TTL batch expiration).
 */
public interface CacheEventPublisher {

    /**
     * Publish a single key change (delta event) to all subscribers.
     * This is the hot-path method — O(1) serialization cost.
     */
    void publishChange(String key, CacheEntry entry);

    /**
     * Publish a batch removal event to all subscribers.
     * Used for bulk operations like TTL expiration.
     */
    void publishRemovals(java.util.Set<String> removedKeys);

    /**
     * Publish a full store snapshot to all subscribers.
     * Use sparingly — O(n) serialization cost.
     */
    void publishStoreSnapshot(Map<String, CacheEntry> store);
}

