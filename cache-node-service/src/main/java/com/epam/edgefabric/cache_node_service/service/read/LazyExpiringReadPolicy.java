package com.epam.edgefabric.cache_node_service.service.read;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.service.store.CacheStore;

import java.util.Optional;
import java.util.function.Predicate;

public class LazyExpiringReadPolicy implements CacheReadPolicy {

    @Override
    public Optional<CacheEntry> read(String key,
                                     CacheStore store,
                                     Predicate<CacheEntry> expirationChecker) {
        Optional<CacheEntry> optEntry = store.get(key);
        if (optEntry.isEmpty()) {
            return Optional.empty();
        }
        CacheEntry entry = optEntry.get();
        if (expirationChecker.test(entry)) {
            return Optional.of(entry);
        }
        store.remove(key);
        return Optional.empty();
    }
}
