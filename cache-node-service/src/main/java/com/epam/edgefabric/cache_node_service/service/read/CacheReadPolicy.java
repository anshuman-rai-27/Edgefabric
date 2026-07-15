package com.epam.edgefabric.cache_node_service.service.read;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.service.store.CacheStore;

import java.util.Optional;
import java.util.function.Predicate;

public interface CacheReadPolicy {
    Optional<CacheEntry> read(String key,
                              CacheStore store,
                              Predicate<CacheEntry> expirationChecker);
}
