package com.epam.edgefabric.cache_node_service.service.eviction;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;

public interface EvictionStrategy {
    void access(String key);
    void insert(String key, CacheEntry entry);
    void remove(String key);
}
