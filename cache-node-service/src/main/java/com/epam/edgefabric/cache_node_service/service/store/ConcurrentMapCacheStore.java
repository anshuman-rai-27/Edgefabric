package com.epam.edgefabric.cache_node_service.service.store;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * In-memory CacheStore implementation using ConcurrentHashMap
 */
public class ConcurrentMapCacheStore implements CacheStore {

    private static final String KEY_NOT_NULL_MSG = "Key must not be null";

    private final ConcurrentMap<String, CacheEntry> store;

    public ConcurrentMapCacheStore() {
        this.store = new ConcurrentHashMap<>();
    }

    // For testing/configuration injection
    public ConcurrentMapCacheStore(ConcurrentMap<String, CacheEntry> store) {
        this.store = Objects.requireNonNull(store, "Store must not be null");
    }

    // Metrics-aware constructor — delegates with "default" node_id (test/legacy use)
    public ConcurrentMapCacheStore(ConcurrentMap<String, CacheEntry> store, MeterRegistry meterRegistry) {
        this(store, meterRegistry, "default");
    }

    // Full constructor — registers cache_store_size gauge tagged with node_id
    public ConcurrentMapCacheStore(ConcurrentMap<String, CacheEntry> store, MeterRegistry meterRegistry, String nodeId) {
        this.store = Objects.requireNonNull(store, "Store must not be null");
        Objects.requireNonNull(meterRegistry, "MeterRegistry must not be null");
        Gauge.builder("cache_store_size", this.store, Map::size)
                .tag("node_id", nodeId != null ? nodeId : "default")
                .register(meterRegistry);
    }

    @Override
    public void put(String key, CacheEntry entry) {
        Objects.requireNonNull(key, KEY_NOT_NULL_MSG);
        Objects.requireNonNull(entry, "Entry must not be null");
        store.put(key, entry);
    }

    @Override
    public Optional<CacheEntry> get(String key) {
        Objects.requireNonNull(key, KEY_NOT_NULL_MSG);
        return Optional.ofNullable(store.get(key));
    }

    @Override
    public void remove(String key) {
        Objects.requireNonNull(key, KEY_NOT_NULL_MSG);
        store.remove(key);
    }

    @Override
    public Map<String, CacheEntry> getAll() {
        return Collections.unmodifiableMap(store);
    }

    @Override
    public boolean containsKey(String key) {
        Objects.requireNonNull(key, KEY_NOT_NULL_MSG);
        return store.containsKey(key);
    }

    @Override
    public int size() {
        return store.size();
    }
}