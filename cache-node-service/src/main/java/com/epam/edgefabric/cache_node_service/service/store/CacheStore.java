package com.epam.edgefabric.cache_node_service.service.store;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import java.util.Map;
import java.util.Optional;

/**
 * Abstraction for cache storage operations.
 * Enables different implementations (in-memory, persistent, etc.)
 */
public interface CacheStore {

    /**
     * Store or update an entry
     */
    void put(String key, CacheEntry entry);

    /**
     * Retrieve an entry if it exists
     */
    Optional<CacheEntry> get(String key);

    /**
     * Remove an entry
     */
    void remove(String key);

    /**
     * Get an unmodifiable view of all entries (for snapshot operations)
     */
    Map<String, CacheEntry> getAll();

    /**
     * Check if key exists
     */
    boolean containsKey(String key);

    /**
     * Get store size
     */
    int size();
}