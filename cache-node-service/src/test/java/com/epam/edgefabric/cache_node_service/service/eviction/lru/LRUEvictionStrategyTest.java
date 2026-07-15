package com.epam.edgefabric.cache_node_service.service.eviction.lru;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.model.lru.DoublyLinkedList;
import com.epam.edgefabric.cache_node_service.service.store.CacheStore;
import com.epam.edgefabric.cache_node_service.service.store.ConcurrentMapCacheStore;
import com.epam.edgefabric.cache_node_service.service.ttl.TTLRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LRUEvictionStrategyTest {

    private LRUEvictionStrategy evictionStrategy;
    private ConcurrentMap<String, CacheEntry> store;
    private CacheStore cacheStore;
    private TTLRegistry ttlRegistry;
    private MeterRegistry meterRegistry;

    private static final long SMALL_THRESHOLD_BYTES = 120L;

    @BeforeEach
    void setUp() throws Exception {
        store = new ConcurrentHashMap<>();
        cacheStore = new ConcurrentMapCacheStore(store);
        ttlRegistry = mock(TTLRegistry.class);
        meterRegistry = new SimpleMeterRegistry();

        evictionStrategy = new LRUEvictionStrategy(
                cacheStore, 1000, 0.75, ttlRegistry, System::currentTimeMillis, meterRegistry);

        Field threshold = LRUEvictionStrategy.class.getDeclaredField("evictionThreshold");
        threshold.setAccessible(true);
        threshold.set(evictionStrategy, SMALL_THRESHOLD_BYTES);
    }

    // ── Existing behavioural tests ───────────────────────────────────────────

    @Test
    void shouldInsertEntries() throws Exception {
        CacheEntry entry = mock(CacheEntry.class);
        when(entry.estimatedSize()).thenReturn(50L);
        evictionStrategy.insert("A", entry);
        assertTrue(getNodeIndex().containsKey("A"));
    }

    @Test
    void shouldUpdateEntrySize() throws Exception {
        CacheEntry entry1 = mock(CacheEntry.class);
        when(entry1.estimatedSize()).thenReturn(100L);
        CacheEntry entry2 = mock(CacheEntry.class);
        when(entry2.estimatedSize()).thenReturn(40L);
        evictionStrategy.insert("A", entry1);
        evictionStrategy.insert("A", entry2);
        assertEquals(40L, getCurrentSize());
    }

    @Test
    void shouldRemoveEntry() throws Exception {
        CacheEntry entry = mock(CacheEntry.class);
        when(entry.estimatedSize()).thenReturn(50L);
        evictionStrategy.insert("A", entry);
        evictionStrategy.remove("A");
        assertEquals(0L, getCurrentSize());
    }

    @Test
    void shouldMoveEntryToHeadOnAccess() throws Exception {
        CacheEntry entryA = createEntry("A", 20, futureTime());
        CacheEntry entryB = createEntry("B", 20, futureTime());
        evictionStrategy.insert("A", entryA);
        evictionStrategy.insert("B", entryB);
        evictionStrategy.access("A");
        invokeProcessBuffer();
        assertEquals("A", getHeadKey());
    }

    @Test
    void shouldEvictExpiredEntries() throws Exception {
        CacheEntry expired = createEntry("expired", 80, pastTime());
        CacheEntry valid   = createEntry("valid",   80, futureTime());
        evictionStrategy.insert("expired", expired);
        evictionStrategy.insert("valid",   valid);
        cacheStore.put("expired", expired);
        cacheStore.put("valid",   valid);
        CacheEntry trigger = createEntry("trigger", 80, futureTime());
        evictionStrategy.insert("trigger", trigger);
        invokeProcessBuffer();
        assertFalse(getNodeIndex().containsKey("expired"));
        assertTrue(getNodeIndex().containsKey("valid"));
        verify(ttlRegistry).unregister(eq("expired"), anyLong());
    }

    @Test
    void shouldNotEvictIfNoExpiredEntries() throws Exception {
        CacheEntry e1 = createEntry("A", 60, futureTime());
        CacheEntry e2 = createEntry("B", 60, futureTime());
        CacheEntry e3 = createEntry("C", 60, futureTime());
        evictionStrategy.insert("A", e1);
        evictionStrategy.insert("B", e2);
        evictionStrategy.insert("C", e3);
        assertEquals(3, getNodeIndex().size());
        verify(ttlRegistry, never()).unregister(anyString(), anyLong());
    }

    @Test
    void shouldHandleNullSafely() {
        assertDoesNotThrow(() -> evictionStrategy.remove(null));
    }

    // ── US-7.1 Metrics — cache_evictions_total{reason=lru} ──────────────────

    @Nested
    @DisplayName("Metrics — US-7.1 cache_evictions_total{reason=lru}")
    class LruEvictionCounterTests {

        @Test
        @DisplayName("should increment lru eviction counter by number of evicted entries in one pass")
        void should_incrementLruEvictionCounter_when_expiredEntriesAreEvicted() throws Exception {
            CacheEntry expired1 = expiredEntry("ev1", 80L);
            CacheEntry expired2 = expiredEntry("ev2", 80L);
            evictionStrategy.insert("ev1", expired1);
            evictionStrategy.insert("ev2", expired2);
            cacheStore.put("ev1", expired1);
            cacheStore.put("ev2", expired2);
            CacheEntry trigger = liveEntry("trigger", 80L);
            evictionStrategy.insert("trigger", trigger);
            cacheStore.put("trigger", trigger);
            invokeProcessBuffer();
            assertThat(lruEvictionCounter().count()).isEqualTo(2.0);
        }

        @Test
        @DisplayName("should NOT increment lru eviction counter when no entries are evicted")
        void should_notIncrementLruCounter_when_noEvictionOccurs() throws Exception {
            CacheEntry small = liveEntry("small", 10L);
            evictionStrategy.insert("small", small);
            cacheStore.put("small", small);
            invokeProcessBuffer();
            assertThat(lruEvictionCounter().count()).isZero();
        }

        @Test
        @DisplayName("should accumulate lru eviction counter across multiple eviction passes")
        void should_accumulateLruEvictionCounter_when_multipleEvictionPassesOccur() throws Exception {
            // pass 1: evict 1
            CacheEntry exp1 = expiredEntry("pass1-ev", 80L);
            evictionStrategy.insert("pass1-ev", exp1); cacheStore.put("pass1-ev", exp1);
            CacheEntry t1 = liveEntry("t1", 80L);
            evictionStrategy.insert("t1", t1); cacheStore.put("t1", t1);
            invokeProcessBuffer();

            // pass 2: evict 1 more
            CacheEntry exp2 = expiredEntry("pass2-ev", 80L);
            evictionStrategy.insert("pass2-ev", exp2); cacheStore.put("pass2-ev", exp2);
            CacheEntry t2 = liveEntry("t2", 80L);
            evictionStrategy.insert("t2", t2); cacheStore.put("t2", t2);
            invokeProcessBuffer();

            assertThat(lruEvictionCounter().count()).isEqualTo(2.0);
        }

        @Test
        @DisplayName("lru eviction counter starts at 0 before any inserts")
        void should_startAtZero_when_noEvictionsHaveOccurred() {
            assertThat(lruEvictionCounter().count()).isZero();
        }
    }

    // ── US-7.1 Metrics — cache_store_bytes Gauge ────────────────────────────

    @Nested
    @DisplayName("Metrics — US-7.1 cache_store_bytes gauge")
    class StoreBytesGaugeTests {

        @Test
        @DisplayName("should register cache_store_bytes gauge upon construction")
        void should_registerStoreBytesGauge_when_constructed() {
            assertThat(meterRegistry.find("cache_store_bytes").gauge()).isNotNull();
        }

        @Test
        @DisplayName("should reflect 0 when no entries have been inserted")
        void should_reportZero_when_noEntriesInserted() {
            assertThat(storeBytesGaugeValue()).isZero();
        }

        @Test
        @DisplayName("should reflect currentSize after a single insert")
        void should_reflectCurrentSize_when_entryIsInserted() throws Exception {
            evictionStrategy.insert("g1", liveEntry("g1", 200L));
            assertThat(storeBytesGaugeValue()).isEqualTo(getCurrentSizeViaField());
            assertThat(storeBytesGaugeValue()).isEqualTo(200.0);
        }

        @Test
        @DisplayName("should increase when entry is inserted")
        void should_increaseStoreBytesGauge_when_entryInserted() {
            double before = storeBytesGaugeValue();
            evictionStrategy.insert("g2", liveEntry("g2", 150L));
            assertThat(storeBytesGaugeValue()).isGreaterThan(before);
        }

        @Test
        @DisplayName("should decrease when entry is removed")
        void should_decreaseStoreBytesGauge_when_entryRemoved() {
            evictionStrategy.insert("g3", liveEntry("g3", 100L));
            double afterInsert = storeBytesGaugeValue();
            evictionStrategy.remove("g3");
            assertThat(storeBytesGaugeValue()).isLessThan(afterInsert);
            assertThat(storeBytesGaugeValue()).isZero();
        }

        @Test
        @DisplayName("should adjust when entry is updated with a smaller entry")
        void should_adjustStoreBytesGauge_when_entryUpdatedWithSmallerEntry() {
            evictionStrategy.insert("g4", liveEntry("g4", 200L));
            evictionStrategy.insert("g4", liveEntry("g4", 50L));
            assertThat(storeBytesGaugeValue()).isEqualTo(50.0);
        }

        @Test
        @DisplayName("should accumulate bytes for multiple distinct keys")
        void should_sumBytesForMultipleEntries_when_multipleInsertsDone() {
            evictionStrategy.insert("m1", liveEntry("m1", 100L));
            evictionStrategy.insert("m2", liveEntry("m2", 200L));
            evictionStrategy.insert("m3", liveEntry("m3", 50L));
            assertThat(storeBytesGaugeValue()).isEqualTo(350.0);
        }

        @Test
        @DisplayName("should return 0 after all entries have been removed")
        void should_returnZeroGauge_when_allEntriesRemoved() {
            evictionStrategy.insert("d1", liveEntry("d1", 100L));
            evictionStrategy.insert("d2", liveEntry("d2", 100L));
            evictionStrategy.remove("d1");
            evictionStrategy.remove("d2");
            assertThat(storeBytesGaugeValue()).isZero();
        }
    }

    @Nested
    @DisplayName("Metrics — US-7.1 MeterRegistry constructor contract")
    class MetricsRegistryContractTests {

        @Test
        @DisplayName("should throw NullPointerException when MeterRegistry is null")
        void should_throwNullPointerException_when_meterRegistryIsNull() {
            assertThrows(NullPointerException.class, () -> new LRUEvictionStrategy(
                    cacheStore, 1000, 0.75, ttlRegistry, System::currentTimeMillis, null));
        }

        @Test
        @DisplayName("should register both lru counter and store_bytes gauge upon construction")
        void should_registerLruCounterAndStoreBytesGauge_when_constructed() {
            assertThat(meterRegistry.find("cache_evictions_total").tags("reason", "lru").counter()).isNotNull();
            assertThat(meterRegistry.find("cache_store_bytes").gauge()).isNotNull();
        }
    }

    // ── Private helpers ──────────────────────────────────────────────────────

    private CacheEntry createEntry(String key, long size, long expiresAt) {
        CacheEntry entry = mock(CacheEntry.class);
        when(entry.estimatedSize()).thenReturn(size);
        when(entry.getKey()).thenReturn(key);
        when(entry.getExpiresAt()).thenReturn(expiresAt);
        return entry;
    }

    private CacheEntry liveEntry(String key, long sizeBytes) {
        CacheEntry entry = mock(CacheEntry.class);
        when(entry.estimatedSize()).thenReturn(sizeBytes);
        when(entry.getKey()).thenReturn(key);
        when(entry.getExpiresAt()).thenReturn(System.currentTimeMillis() + 60_000L);
        return entry;
    }

    private CacheEntry expiredEntry(String key, long sizeBytes) {
        CacheEntry entry = mock(CacheEntry.class);
        when(entry.estimatedSize()).thenReturn(sizeBytes);
        when(entry.getKey()).thenReturn(key);
        when(entry.getExpiresAt()).thenReturn(System.currentTimeMillis() - 60_000L);
        return entry;
    }

    private long futureTime() { return System.currentTimeMillis() + 60000; }
    private long pastTime()   { return System.currentTimeMillis() - 60000; }

    private Map<String, ?> getNodeIndex() throws Exception {
        Field field = LRUEvictionStrategy.class.getDeclaredField("nodeIndex");
        field.setAccessible(true);
        return (Map<String, ?>) field.get(evictionStrategy);
    }

    private long getCurrentSize() throws Exception {
        Field field = LRUEvictionStrategy.class.getDeclaredField("currentSize");
        field.setAccessible(true);
        return ((AtomicLong) field.get(evictionStrategy)).get();
    }

    private double getCurrentSizeViaField() throws Exception {
        return (double) getCurrentSize();
    }

    private String getHeadKey() throws Exception {
        Field listField = LRUEvictionStrategy.class.getDeclaredField("lruList");
        listField.setAccessible(true);
        return ((DoublyLinkedList) listField.get(evictionStrategy)).getHead().getKey();
    }

    private void invokeProcessBuffer() throws Exception {
        var method = LRUEvictionStrategy.class.getDeclaredMethod("processAccessBuffer");
        method.setAccessible(true);
        method.invoke(evictionStrategy);
    }

    private Counter lruEvictionCounter() {
        return meterRegistry.counter("cache_evictions_total", "reason", "lru");
    }

    private double storeBytesGaugeValue() {
        Gauge gauge = meterRegistry.find("cache_store_bytes").gauge();
        assertThat(gauge).as("cache_store_bytes gauge must be registered").isNotNull();
        return gauge.value();
    }
}
