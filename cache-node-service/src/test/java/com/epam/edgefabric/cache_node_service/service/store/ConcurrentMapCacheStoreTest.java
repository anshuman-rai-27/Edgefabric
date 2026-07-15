package com.epam.edgefabric.cache_node_service.service.store;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ConcurrentMapCacheStoreTest {

    private MeterRegistry meterRegistry;
    private ConcurrentMap<String, CacheEntry> backingMap;
    private ConcurrentMapCacheStore cacheStore;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        backingMap    = new ConcurrentHashMap<>();
        cacheStore    = new ConcurrentMapCacheStore(backingMap, meterRegistry);
    }

    // ── Existing behavioural tests ───────────────────────────────────────────

    @Test
    @DisplayName("No-arg constructor should create an empty store")
    void noArgConstructor_ShouldCreateEmptyStore() {
        ConcurrentMapCacheStore store = new ConcurrentMapCacheStore();
        assertThat(store.size()).isZero();
        assertThat(store.getAll()).isEmpty();
    }

    @Test
    @DisplayName("size should reflect the number of entries")
    void size_ShouldReturnCorrectCount() {
        CacheEntry entry = new CacheEntry.Builder()
                .key("k1").value("v1".getBytes()).contentType("text/plain")
                .version(1L).ttl(60000L).timeProvider(System::currentTimeMillis).build();
        cacheStore.put("k1", entry);
        assertThat(cacheStore.size()).isEqualTo(1);
        cacheStore.remove("k1");
        assertThat(cacheStore.size()).isZero();
    }

    // ── Helper ───────────────────────────────────────────────────────────────

    private CacheEntry anEntry(String key) {
        return new CacheEntry.Builder()
                .key(key).value("v".getBytes()).contentType("text/plain")
                .version(1L).ttl(60_000L).timeProvider(System::currentTimeMillis).build();
    }

    private double storeSizeGaugeValue() {
        Gauge gauge = meterRegistry.find("cache_store_size").gauge();
        assertThat(gauge).as("cache_store_size gauge must be registered").isNotNull();
        return gauge.value();
    }

    // ── US-7.1 Metrics — cache_store_size Gauge ─────────────────────────────

    @Nested
    @DisplayName("Metrics — US-7.1 cache_store_size gauge — happy path")
    class StoreSizeGaugeHappyPath {

        @Test
        @DisplayName("should register cache_store_size gauge upon construction")
        void should_registerStoreSizeGauge_when_constructed() {
            assertThat(meterRegistry.find("cache_store_size").gauge()).isNotNull();
        }

        @Test
        @DisplayName("should report 0 when the store is empty")
        void should_reportZero_when_storeIsEmpty() {
            assertThat(storeSizeGaugeValue()).isZero();
        }

        @Test
        @DisplayName("should reflect 1 after a single entry is added")
        void should_reportOne_when_singleEntryAdded() {
            cacheStore.put("k1", anEntry("k1"));
            assertThat(storeSizeGaugeValue()).isEqualTo(1.0);
        }

        @Test
        @DisplayName("should reflect actual count after multiple entries are added")
        void should_reflectActualCount_when_multipleEntriesAdded() {
            cacheStore.put("k1", anEntry("k1"));
            cacheStore.put("k2", anEntry("k2"));
            cacheStore.put("k3", anEntry("k3"));
            assertThat(storeSizeGaugeValue()).isEqualTo(3.0);
            assertThat(storeSizeGaugeValue()).isEqualTo(cacheStore.size());
        }

        @Test
        @DisplayName("should decrease by 1 after an entry is removed")
        void should_decreaseByOne_when_entryRemoved() {
            cacheStore.put("k1", anEntry("k1"));
            cacheStore.put("k2", anEntry("k2"));
            cacheStore.remove("k1");
            assertThat(storeSizeGaugeValue()).isEqualTo(1.0);
        }

        @Test
        @DisplayName("should return 0 after all entries are removed")
        void should_returnZero_when_allEntriesRemoved() {
            cacheStore.put("k1", anEntry("k1"));
            cacheStore.put("k2", anEntry("k2"));
            cacheStore.remove("k1");
            cacheStore.remove("k2");
            assertThat(storeSizeGaugeValue()).isZero();
        }

        @Test
        @DisplayName("should NOT increase when the same key is overwritten")
        void should_notIncreaseSize_when_existingKeyIsOverwritten() {
            cacheStore.put("dup", anEntry("dup"));
            cacheStore.put("dup", anEntry("dup"));
            assertThat(storeSizeGaugeValue()).isEqualTo(1.0);
        }
    }

    @Nested
    @DisplayName("Metrics — US-7.1 gauge reflects real-time state")
    class RealTimeReflectionTests {

        @Test
        @DisplayName("gauge should track store size in real time as entries are added and removed")
        void should_trackStoreSizeInRealTime_when_entriesAddedAndRemoved() {
            assertThat(storeSizeGaugeValue()).isZero();
            cacheStore.put("rt1", anEntry("rt1"));
            assertThat(storeSizeGaugeValue()).isEqualTo(1.0);
            cacheStore.put("rt2", anEntry("rt2"));
            assertThat(storeSizeGaugeValue()).isEqualTo(2.0);
            cacheStore.remove("rt1");
            assertThat(storeSizeGaugeValue()).isEqualTo(1.0);
            cacheStore.remove("rt2");
            assertThat(storeSizeGaugeValue()).isZero();
        }

        @Test
        @DisplayName("gauge should read directly from backing map, reflecting external mutations")
        void should_reflectExternalBackingMapMutations_when_gaugeQueried() {
            backingMap.put("direct-1", anEntry("direct-1"));
            backingMap.put("direct-2", anEntry("direct-2"));
            assertThat(storeSizeGaugeValue()).isEqualTo(2.0);
        }
    }

    @Nested
    @DisplayName("Metrics — US-7.1 boundary values")
    class BoundaryValueTests {

        @ParameterizedTest(name = "n={0} entries inserted")
        @ValueSource(ints = {0, 1, 2, 10, 100})
        @DisplayName("gauge should always equal store.size() for any number of entries")
        void should_matchStoreSizeMethod_for_variousEntryCounts(int n) {
            for (int i = 0; i < n; i++) cacheStore.put("key-" + i, anEntry("key-" + i));
            assertThat(storeSizeGaugeValue()).isEqualTo(cacheStore.size());
        }
    }

    @Nested
    @DisplayName("Metrics — US-7.1 concurrent safety")
    class ConcurrentSafetyTests {

        @Test
        @DisplayName("gauge should remain consistent with store.size() under concurrent puts and removes")
        void should_remainConsistentWithStoreSize_under_concurrentPutsAndRemoves() throws InterruptedException {
            int threadCount = 8;
            int writesPerThread = 50;
            CountDownLatch latch = new CountDownLatch(threadCount);
            try (ExecutorService executor = Executors.newFixedThreadPool(threadCount)) {
                for (int t = 0; t < threadCount; t++) {
                    int threadIdx = t;
                    executor.submit(() -> {
                        try {
                            for (int i = 0; i < writesPerThread; i++) {
                                String key = "t" + threadIdx + "-k" + i;
                                cacheStore.put(key, anEntry(key));
                            }
                            for (int i = 0; i < writesPerThread; i++) {
                                cacheStore.remove("t" + threadIdx + "-k" + i);
                            }
                        } finally {
                            latch.countDown();
                        }
                    });
                }
                boolean completed = latch.await(5, TimeUnit.SECONDS);
                assertThat(completed).as("all threads should finish within 5 s").isTrue();
            }
            assertThat(storeSizeGaugeValue()).isEqualTo(cacheStore.size());
        }
    }

    @Nested
    @DisplayName("Metrics — US-7.1 MeterRegistry constructor contract")
    class RegistryInjectionTests {

        @Test
        @DisplayName("should throw NullPointerException when MeterRegistry is null")
        void should_throwNullPointerException_when_meterRegistryIsNull() {
            ConcurrentMap<String, CacheEntry> map = new ConcurrentHashMap<>();
            assertThrows(NullPointerException.class,
                    () -> new ConcurrentMapCacheStore(map, null));
        }

        @Test
        @DisplayName("no-arg constructor should work without a MeterRegistry")
        void should_compileAndWork_when_noArgConstructorUsed() {
            ConcurrentMapCacheStore legacyStore = new ConcurrentMapCacheStore();
            legacyStore.put("k", anEntry("k"));
            assertThat(legacyStore.size()).isEqualTo(1);
        }
    }
}
