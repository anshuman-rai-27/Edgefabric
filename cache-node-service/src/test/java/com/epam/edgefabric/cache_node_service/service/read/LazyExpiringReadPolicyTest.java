package com.epam.edgefabric.cache_node_service.service.read;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.service.store.CacheStore;
import com.epam.edgefabric.cache_node_service.service.store.ConcurrentMapCacheStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("LazyExpiringReadPolicy")
class LazyExpiringReadPolicyTest {

    private LazyExpiringReadPolicy readPolicy;
    private CacheStore store;
    private ConcurrentMap<String, CacheEntry> rawStore;

    @BeforeEach
    void setUp() {
        rawStore = new ConcurrentHashMap<>();
        store = new ConcurrentMapCacheStore(rawStore);
        readPolicy = new LazyExpiringReadPolicy();
    }

    @Test
    @DisplayName("Should return entry when not expired")
    void read_ValidEntry_ShouldReturnPresent() {
        CacheEntry entry = new CacheEntry.Builder()
                .key("k")
                .value("v".getBytes())
                .contentType("text/plain")
                .version(1L)
                .ttl(60000L)
                .timeProvider(System::currentTimeMillis)
                .build();
        store.put("k", entry);

        Optional<CacheEntry> result = readPolicy.read("k", store, e -> true);

        assertThat(result).isPresent();
        assertThat(result.get().getKey()).isEqualTo("k");
    }

    @Test
    @DisplayName("Should return empty and remove when expired")
    void read_ExpiredEntry_ShouldReturnEmptyAndRemove() {
        CacheEntry entry = new CacheEntry.Builder()
                .key("k")
                .value("v".getBytes())
                .contentType("text/plain")
                .version(1L)
                .ttl(1L)
                .timeProvider(() -> 0L)
                .build();
        store.put("k", entry);

        Optional<CacheEntry> result = readPolicy.read("k", store, e -> false);

        assertThat(result).isEmpty();
        assertThat(store.containsKey("k")).isFalse();
    }

    @Test
    @DisplayName("Should return empty when key does not exist")
    void read_MissingKey_ShouldReturnEmpty() {
        Optional<CacheEntry> result = readPolicy.read("missing", store, e -> true);

        assertThat(result).isEmpty();
    }
}

