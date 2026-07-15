package com.epam.edgefabric.cache_node_service.service;

import com.epam.edgefabric.cache_node_service.TestConfig;
import com.epam.edgefabric.cache_node_service.dto.LoadBalancerRequest;
import com.epam.edgefabric.cache_node_service.enums.CacheWriteResult;
import com.epam.edgefabric.cache_node_service.exception.KeyValueException;
import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.service.eviction.EvictionStrategy;
import com.epam.edgefabric.cache_node_service.service.event.CacheEventPublisher;
import com.epam.edgefabric.cache_node_service.service.read.LazyExpiringReadPolicy;
import com.epam.edgefabric.cache_node_service.service.store.ConcurrentMapCacheStore;
import com.epam.edgefabric.cache_node_service.service.ttl.TTLService;
import com.epam.edgefabric.cache_node_service.service.wal.WalManager;
import com.epam.edgefabric.cache_node_service.service.write.DefaultCacheWritePolicy;
import com.epam.edgefabric.cache_node_service.util.TestTimeProvider;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;

import org.springframework.test.context.ContextConfiguration;

import java.io.IOException;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import static org.junit.jupiter.api.Assertions.*;


@ContextConfiguration(classes = TestConfig.class)
class CacheServiceImplTest {
    private ConcurrentMap<String, CacheEntry> store;
    private CacheEventPublisher eventPublisher;
    private CacheServiceImpl cacheService;
    private TTLService ttlService;
    private EvictionStrategy evictionStrategy;
    private TestTimeProvider testTimeProvider;
    private MeterRegistry meterRegistry;
    private WalManager walManager;

    @BeforeEach
    void setup() {
        store = new ConcurrentHashMap<>();
        eventPublisher = Mockito.mock(CacheEventPublisher.class);
        ttlService = Mockito.mock(TTLService.class);
        evictionStrategy = Mockito.mock(EvictionStrategy.class);
        testTimeProvider = new TestTimeProvider();
        walManager = Mockito.mock(WalManager.class);
        meterRegistry = new SimpleMeterRegistry();
        cacheService = new CacheServiceImpl(
                new ConcurrentMapCacheStore(store), eventPublisher, ttlService, evictionStrategy,
                new DefaultCacheWritePolicy(), new LazyExpiringReadPolicy(), testTimeProvider,
                walManager, meterRegistry);
    }

    // ── Private helpers for metric tests ────────────────────────────────────

    private CacheEntry liveEntry(String key) {
        return new CacheEntry.Builder()
                .key(key)
                .value("value".getBytes())
                .contentType("text/plain")
                .version(1L)
                .ttl(60_000L)
                .timeProvider(testTimeProvider)
                .build();
    }

    private CacheEntry expiredEntry(String key) {
        // created at epoch 0 with 1 s TTL → already expired at testTimeProvider time 1_000_000
        return new CacheEntry.Builder()
                .key(key)
                .value("value".getBytes())
                .contentType("text/plain")
                .version(1L)
                .ttl(1000L)
                .timeProvider(() -> 0L)
                .build();
    }

    private Counter counterFor(String metricName, String... tags) {
        return meterRegistry.counter(metricName, tags);
    }

    // ── Existing tests ───────────────────────────────────────────────────────

    @Nested
    @DisplayName("read() method")
    class ReadMethod {

        @Test
        @DisplayName("Should return entry when key exists and not expired")
        void read_ShouldReturnEntry_WhenKeyExistsAndNotExpired() throws InterruptedException {
            String key = "valid-key";
            CacheEntry validEntry = new CacheEntry.Builder()
                    .key(key)
                    .value("data".getBytes())
                    .contentType("text/plain")
                    .version(1L)
                    .ttl(60000L)
                    .timeProvider(System::currentTimeMillis)
                    .build();
            store.put(key, validEntry);

            Optional<CacheEntry> result = cacheService.read(key);

            assertThat(result).isPresent();
            assertThat(result.get().getKey()).isEqualTo(key);
        }

        @Test
        @DisplayName("Should return empty and remove entry when key exists but expired")
        void read_ShouldReturnEmptyAndRemove_WhenKeyExistsButExpired() throws InterruptedException {
            String key = "expired-key";
            CacheEntry expiredEntry = new CacheEntry.Builder()
                    .key(key)
                    .value("data".getBytes())
                    .contentType("text/plain")
                    .version(1L)
                    .ttl(1000L)
                    .timeProvider(() -> 0L)
                    .build();
            store.put(key, expiredEntry);
            testTimeProvider.setCurrentTime(2000L);

            Optional<CacheEntry> result = cacheService.read(key);

            assertThat(result).isEmpty();
            assertThat(store.containsKey(key)).isFalse();
        }

        @Test
        @DisplayName("Should return empty when key does not exist")
        void read_ShouldReturnEmpty_WhenKeyDoesNotExist() throws InterruptedException {
            Optional<CacheEntry> result = cacheService.read("non-existent-key");
            assertThat(result).isEmpty();
        }

        @Test
        @DisplayName("Should throw exception for null key")
        void read_ShouldThrowException_WhenKeyIsNull() {
            assertThrows(KeyValueException.class, () -> cacheService.read(null));
        }

        @Test
        @DisplayName("Should throw exception for empty key")
        void read_ShouldThrowException_WhenKeyIsEmpty() {
            assertThrows(KeyValueException.class, () -> cacheService.read(""));
        }
    }

    @Test
    void read_ValidEntry_ShouldReturnEntry() throws InterruptedException {
        String key = "user:123";
        testTimeProvider.setCurrentTime(1000L);
        CacheEntry entry = new CacheEntry.Builder()
                .key(key).value("john".getBytes()).contentType("text/plain")
                .version(1L).ttl(60_000L).timeProvider(testTimeProvider).build();
        store.put(key, entry);
        Optional<CacheEntry> result = cacheService.read(key);
        assertTrue(result.isPresent());
        assertEquals(key, result.get().getKey());
        assertTrue(store.containsKey(key));
    }

    @Test
    void read_InvalidEntry_ShouldReturnEmpty() throws InterruptedException {
        String key = "user:123";
        testTimeProvider.setCurrentTime(1000L);
        CacheEntry entry = new CacheEntry.Builder()
                .key(key).value("expiredData".getBytes()).contentType("text/plain")
                .version(1L).ttl(10L).timeProvider(testTimeProvider).build();
        store.put(key, entry);
        testTimeProvider.setCurrentTime(1011L);
        Optional<CacheEntry> result = cacheService.read(key);
        assertTrue(result.isEmpty());
        assertFalse(store.containsKey(key));
    }

    @Test
    void read_NonExistentKey_ShouldReturnEmpty() throws InterruptedException {
        Optional<CacheEntry> result = cacheService.read("nonExistentKey");
        assertTrue(result.isEmpty());
    }

    @Test
    void lazyExpiration_EntryStaysUntilRead() throws InterruptedException {
        String key = "user:123";
        testTimeProvider.setCurrentTime(1000L);
        CacheEntry entry = new CacheEntry.Builder()
                .key(key).value("content".getBytes()).contentType("text/plain")
                .version(1L).ttl(10L).timeProvider(testTimeProvider).build();
        store.put(key, entry);
        assertTrue(store.containsKey(key));
        cacheService.read(key);
        assertTrue(store.containsKey(key));
    }

    @Test
    void read_JustBeforeExpiry_ShouldReturnEmpty() throws InterruptedException {
        String key = "almost:expired";
        testTimeProvider.setCurrentTime(1000L);
        CacheEntry entry = new CacheEntry.Builder()
                .key(key).value("content".getBytes()).contentType("text/plain")
                .version(1L).ttl(1000L).timeProvider(testTimeProvider).build();
        store.put(key, entry);
        testTimeProvider.setCurrentTime(1999L);
        assertTrue(store.containsKey(key));
        Optional<CacheEntry> result = cacheService.read(key);
        assertTrue(result.isPresent());
    }

    @Test
    void read_CacheEntryWithNullKey_ShouldThrowException() {
        assertThrows(KeyValueException.class, () -> cacheService.read(null));
    }

    @Test
    void write_NewKey_ShouldReturnCreated() throws InterruptedException {
        String key = "foo";
        LoadBalancerRequest req = new LoadBalancerRequest("bar".getBytes(), "text/plain", 1L, null);
        CacheWriteResult result = cacheService.write(key, req);
        assertEquals(CacheWriteResult.CREATED, result);
        assertTrue(store.containsKey(key));
        Mockito.verify(ttlService).register(Mockito.eq(key), Mockito.anyLong());
        Mockito.verify(eventPublisher).publishChange(Mockito.eq(key), Mockito.any());
    }

    @Test
    void write_SameValue_ShouldReturnIdempotent() throws InterruptedException {
        String key = "foo";
        byte[] data = "bar".getBytes();
        CacheEntry entry = new CacheEntry.Builder()
                .key(key).value(data).contentType("text/plain")
                .version(1L).ttl(1000L).timeProvider(System::currentTimeMillis).build();
        store.put(key, entry);
        LoadBalancerRequest req = new LoadBalancerRequest(data, "text/plain", 1L, null);
        CacheWriteResult result = cacheService.write(key, req);
        assertEquals(CacheWriteResult.IDEMPOTENT, result);
        Mockito.verify(ttlService, Mockito.never()).register(Mockito.any(String.class), Mockito.anyLong());
        Mockito.verify(eventPublisher, Mockito.never()).publishChange(Mockito.anyString(), Mockito.any());
    }

    @Test
    void write_DifferentValue_ShouldReturnUpdated() throws InterruptedException {
        String key = "foo";
        CacheEntry entry = new CacheEntry.Builder()
                .key(key).value("old".getBytes()).contentType("text/plain")
                .version(1L).ttl(1000L).timeProvider(System::currentTimeMillis).build();
        store.put(key, entry);
        LoadBalancerRequest req = new LoadBalancerRequest("new".getBytes(), "text/plain", 1001L, null);
        CacheWriteResult result = cacheService.write(key, req);
        assertEquals(CacheWriteResult.UPDATED, result);
        assertArrayEquals("new".getBytes(), store.get(key).getValue());
        Mockito.verify(ttlService).register(Mockito.eq(key), Mockito.anyLong());
        Mockito.verify(eventPublisher).publishChange(Mockito.eq(key), Mockito.any());
    }

    @Test
    void write_CacheEntryWithNullValue_ShouldThrowException() {
        assertThrows(NullPointerException.class, () -> cacheService.write("foo", null));
    }

    @Test
    void create_CacheServiceImplWithNull_ShouldThrowException() {
        ConcurrentMapCacheStore cacheStore = new ConcurrentMapCacheStore(store);
        DefaultCacheWritePolicy wp = new DefaultCacheWritePolicy();
        LazyExpiringReadPolicy rp = new LazyExpiringReadPolicy();
        assertThrows(NullPointerException.class, () -> new CacheServiceImpl(null, eventPublisher, ttlService, evictionStrategy, wp, rp, testTimeProvider, walManager, meterRegistry));
        assertThrows(NullPointerException.class, () -> new CacheServiceImpl(cacheStore, null, ttlService, evictionStrategy, wp, rp, testTimeProvider, walManager, meterRegistry));
        assertThrows(NullPointerException.class, () -> new CacheServiceImpl(cacheStore, eventPublisher, null, evictionStrategy, wp, rp, testTimeProvider, walManager, meterRegistry));
        assertThrows(NullPointerException.class, () -> new CacheServiceImpl(cacheStore, eventPublisher, ttlService, null, wp, rp, testTimeProvider, walManager, meterRegistry));
    }

    @Test
    void create_CacheServiceImpl_ShouldReturnObject() {
        CacheService cacheObject = new CacheServiceImpl(
                new ConcurrentMapCacheStore(store), eventPublisher, ttlService, evictionStrategy,
                new DefaultCacheWritePolicy(), new LazyExpiringReadPolicy(), testTimeProvider,
                walManager, meterRegistry);
        assertNotNull(cacheObject);
    }

    @Nested
    @DisplayName("getStore() method")
    class GetStoreMethod {

        @Test
        @DisplayName("Should return empty map when no entries exist")
        void getStore_ShouldReturnEmptyMap_WhenNoEntries() {
            assertThat(cacheService.getStore()).isNotNull().isEmpty();
        }

        @Test
        @DisplayName("Should return map with all stored entries")
        void getStore_ShouldReturnAllEntries_WhenEntriesExist() {
            CacheEntry entry1 = new CacheEntry.Builder().key("key1").value("value1".getBytes())
                    .contentType("text/plain").version(1L).ttl(60000L).timeProvider(testTimeProvider).build();
            CacheEntry entry2 = new CacheEntry.Builder().key("key2").value("value2".getBytes())
                    .contentType("text/plain").version(1L).ttl(60000L).timeProvider(testTimeProvider).build();
            store.put("key1", entry1);
            store.put("key2", entry2);
            Map<String, CacheEntry> result = cacheService.getStore();
            assertThat(result).hasSize(2).containsKeys("key1", "key2");
        }

        @Test
        @DisplayName("Should return an unmodifiable view of the store")
        void getStore_ShouldReturnUnmodifiableView() {
            Map<String, CacheEntry> result = cacheService.getStore();
            CacheEntry entry = new CacheEntry.Builder().key("test").value("data".getBytes())
                    .contentType("text/plain").version(1L).ttl(60000L).timeProvider(testTimeProvider).build();
            assertThrows(UnsupportedOperationException.class, () -> result.put("illegal", entry));
        }

        @Test
        @DisplayName("Should reflect changes made to the underlying store")
        void getStore_ShouldReflectStoreChanges() {
            assertThat(cacheService.getStore()).isEmpty();
            CacheEntry entry = new CacheEntry.Builder().key("dynamic-key").value("data".getBytes())
                    .contentType("text/plain").version(1L).ttl(60000L).timeProvider(testTimeProvider).build();
            store.put("dynamic-key", entry);
            assertThat(cacheService.getStore()).hasSize(1).containsKey("dynamic-key");
        }
    }

    @Nested
    @DisplayName("timeProvider null-fallback branch")
    class TimeProviderFallback {

        @Test
        @DisplayName("Should default to System::currentTimeMillis when timeProvider is null")
        void constructor_ShouldFallbackToSystemClock_WhenTimeProviderIsNull() throws InterruptedException {
            CacheServiceImpl service = new CacheServiceImpl(
                    new ConcurrentMapCacheStore(store), eventPublisher, ttlService, evictionStrategy,
                    new DefaultCacheWritePolicy(), new LazyExpiringReadPolicy(), null, walManager, meterRegistry);
            LoadBalancerRequest req = new LoadBalancerRequest("val".getBytes(), "text/plain", 1L, null);
            CacheWriteResult result = service.write("k1", req);
            assertEquals(CacheWriteResult.CREATED, result);
            assertTrue(store.containsKey("k1"));
            long now = System.currentTimeMillis();
            assertThat(store.get("k1").getCreatedAt()).isCloseTo(now, org.assertj.core.api.Assertions.within(5000L));
        }
    }

    @Nested
    @DisplayName("read() eviction branch coverage")
    class ReadEvictionBranch {

        @Test
        @DisplayName("Should call evictionStrategy.remove when expired entry is lazily removed")
        void read_ShouldCallEvictionRemove_WhenEntryExpiredDuringRead() throws InterruptedException {
            String key = "expire-me";
            testTimeProvider.setCurrentTime(1000L);
            CacheEntry entry = new CacheEntry.Builder().key(key).value("data".getBytes())
                    .contentType("text/plain").version(1L).ttl(10L).timeProvider(testTimeProvider).build();
            store.put(key, entry);
            testTimeProvider.setCurrentTime(1011L);
            Optional<CacheEntry> result = cacheService.read(key);
            assertThat(result).isEmpty();
            assertFalse(store.containsKey(key));
            Mockito.verify(evictionStrategy).remove(key);
        }

        @Test
        @DisplayName("Should call evictionStrategy.access when entry is present and not expired")
        void read_ShouldCallEvictionAccess_WhenEntryIsValid() throws InterruptedException {
            String key = "valid-key";
            testTimeProvider.setCurrentTime(1000L);
            CacheEntry entry = new CacheEntry.Builder().key(key).value("data".getBytes())
                    .contentType("text/plain").version(1L).ttl(60_000L).timeProvider(testTimeProvider).build();
            store.put(key, entry);
            Optional<CacheEntry> result = cacheService.read(key);
            assertThat(result).isPresent();
            Mockito.verify(evictionStrategy).access(key);
        }

        @Test
        @DisplayName("Should not call eviction when key never existed")
        void read_ShouldNotCallEviction_WhenKeyNeverExisted() throws InterruptedException {
            Optional<CacheEntry> result = cacheService.read("ghost-key");
            assertThat(result).isEmpty();
            Mockito.verify(evictionStrategy, Mockito.never()).access(Mockito.anyString());
            Mockito.verify(evictionStrategy, Mockito.never()).remove(Mockito.anyString());
        }
    }

    // ── US-7.1 Metrics Tests ─────────────────────────────────────────────────

    @Nested
    @DisplayName("Metrics — US-7.1 cache_operations_total — read operations")
    class ReadCounterTests {

        @BeforeEach
        void setTime() {
            testTimeProvider.setCurrentTime(1_000_000L);
        }

        @Test
        @DisplayName("should increment hit counter when key exists and entry is not expired")
        void should_incrementHitCounter_when_readReturnsEntry() throws InterruptedException {
            store.put("k1", liveEntry("k1"));
            cacheService.read("k1");
            assertThat(counterFor("cache_operations_total", "operation", "read", "result", "hit").count())
                    .isEqualTo(1.0);
        }

        @Test
        @DisplayName("should not increment miss counter when read is a hit")
        void should_notIncrementMissCounter_when_readIsHit() throws InterruptedException {
            store.put("k1", liveEntry("k1"));
            cacheService.read("k1");
            assertThat(counterFor("cache_operations_total", "operation", "read", "result", "miss").count())
                    .isZero();
        }

        @Test
        @DisplayName("should increment miss counter when key is absent")
        void should_incrementMissCounter_when_keyDoesNotExist() throws InterruptedException {
            cacheService.read("absent-key");
            assertThat(counterFor("cache_operations_total", "operation", "read", "result", "miss").count())
                    .isEqualTo(1.0);
        }

        @Test
        @DisplayName("should increment miss counter when entry is expired (lazy expiration counts as miss)")
        void should_incrementMissCounter_when_entryIsExpired() throws InterruptedException {
            store.put("stale", expiredEntry("stale"));
            Optional<CacheEntry> result = cacheService.read("stale");
            assertThat(result).isEmpty();
            assertThat(counterFor("cache_operations_total", "operation", "read", "result", "miss").count())
                    .isEqualTo(1.0);
            assertThat(counterFor("cache_operations_total", "operation", "read", "result", "hit").count())
                    .isZero();
        }

        @Test
        @DisplayName("should accumulate hit counter across multiple successful reads")
        void should_accumulateHitCounter_when_multipleHits() throws InterruptedException {
            store.put("k1", liveEntry("k1"));
            cacheService.read("k1");
            cacheService.read("k1");
            cacheService.read("k1");
            assertThat(counterFor("cache_operations_total", "operation", "read", "result", "hit").count())
                    .isEqualTo(3.0);
        }

        @Test
        @DisplayName("should accumulate miss counter across multiple absent reads")
        void should_accumulateMissCounter_when_multipleMisses() throws InterruptedException {
            cacheService.read("x");
            cacheService.read("y");
            cacheService.read("z");
            assertThat(counterFor("cache_operations_total", "operation", "read", "result", "miss").count())
                    .isEqualTo(3.0);
        }

        @Test
        @DisplayName("should track hits and misses independently in a mixed read scenario")
        void should_trackHitAndMissIndependently_when_mixedReads() throws InterruptedException {
            store.put("present", liveEntry("present"));
            cacheService.read("present");
            cacheService.read("present");
            cacheService.read("absent1");
            cacheService.read("absent2");
            cacheService.read("absent3");
            assertThat(counterFor("cache_operations_total", "operation", "read", "result", "hit").count())
                    .isEqualTo(2.0);
            assertThat(counterFor("cache_operations_total", "operation", "read", "result", "miss").count())
                    .isEqualTo(3.0);
        }

        @Test
        @DisplayName("hit/miss counters start at 0 when no reads have occurred")
        void should_startAtZero_when_noReadsHaveOccurred() {
            assertThat(counterFor("cache_operations_total", "operation", "read", "result", "hit").count()).isZero();
            assertThat(counterFor("cache_operations_total", "operation", "read", "result", "miss").count()).isZero();
        }

        @Test
        @DisplayName("should produce correct hit ratio when 1 hit occurs out of 10 reads")
        void should_reflectCorrectHitRatio_when_oneHitInTenReads() throws InterruptedException {
            store.put("only-hit", liveEntry("only-hit"));
            cacheService.read("only-hit");
            for (int i = 0; i < 9; i++) cacheService.read("miss-" + i);
            double hits   = counterFor("cache_operations_total", "operation", "read", "result", "hit").count();
            double misses = counterFor("cache_operations_total", "operation", "read", "result", "miss").count();
            assertThat(hits).isEqualTo(1.0);
            assertThat(misses).isEqualTo(9.0);
            assertThat(hits / (hits + misses)).isEqualTo(0.1);
        }
    }

    @Nested
    @DisplayName("Metrics — US-7.1 cache_operations_total — write operations")
    class WriteCounterTests {

        @BeforeEach
        void setTime() {
            testTimeProvider.setCurrentTime(1_000_000L);
        }

        @Test
        @DisplayName("should increment created counter when writing a new key")
        void should_incrementCreatedCounter_when_keyIsNew() throws InterruptedException {
            CacheWriteResult result = cacheService.write("new-key",
                    new LoadBalancerRequest("val".getBytes(), "text/plain", 1L, null));
            assertThat(result).isEqualTo(CacheWriteResult.CREATED);
            assertThat(counterFor("cache_operations_total", "operation", "write", "result", "created").count())
                    .isEqualTo(1.0);
        }

        @Test
        @DisplayName("should increment updated counter when writing a new version to an existing key")
        void should_incrementUpdatedCounter_when_versionIsHigher() throws InterruptedException {
            store.put("existing", liveEntry("existing")); // version 1
            CacheWriteResult result = cacheService.write("existing",
                    new LoadBalancerRequest("newVal".getBytes(), "text/plain", 2L, null));
            assertThat(result).isEqualTo(CacheWriteResult.UPDATED);
            assertThat(counterFor("cache_operations_total", "operation", "write", "result", "updated").count())
                    .isEqualTo(1.0);
        }

        @Test
        @DisplayName("should increment conflict counter when same version has different content")
        void should_incrementConflictCounter_when_sameVersionDifferentContent() throws InterruptedException {
            store.put("conflict-key", liveEntry("conflict-key")); // version 1, content="value"
            CacheWriteResult result = cacheService.write("conflict-key",
                    new LoadBalancerRequest("different".getBytes(), "text/plain", 1L, null));
            assertThat(result).isEqualTo(CacheWriteResult.CONFLICT);
            assertThat(counterFor("cache_operations_total", "operation", "write", "result", "conflict").count())
                    .isEqualTo(1.0);
        }

        @Test
        @DisplayName("should increment idempotent counter when same version and same content")
        void should_incrementIdempotentCounter_when_sameVersionSameContent() throws InterruptedException {
            LoadBalancerRequest req = new LoadBalancerRequest("val".getBytes(), "text/plain", 1L, null);
            cacheService.write("idem-key", req); // CREATED
            CacheWriteResult result = cacheService.write("idem-key", req); // IDEMPOTENT
            assertThat(result).isEqualTo(CacheWriteResult.IDEMPOTENT);
            assertThat(counterFor("cache_operations_total", "operation", "write", "result", "idempotent").count())
                    .isEqualTo(1.0);
        }

        @Test
        @DisplayName("should increment idempotent counter when incoming version is stale")
        void should_incrementIdempotentCounter_when_incomingVersionIsStale() throws InterruptedException {
            CacheEntry v5Entry = new CacheEntry.Builder().key("stale-write").value("data".getBytes())
                    .contentType("text/plain").version(5L).ttl(60_000L).timeProvider(testTimeProvider).build();
            store.put("stale-write", v5Entry);
            CacheWriteResult result = cacheService.write("stale-write",
                    new LoadBalancerRequest("data".getBytes(), "text/plain", 2L, null));
            assertThat(result).isEqualTo(CacheWriteResult.IDEMPOTENT);
            assertThat(counterFor("cache_operations_total", "operation", "write", "result", "idempotent").count())
                    .isEqualTo(1.0);
        }

        @Test
        @DisplayName("should NOT increment created/updated counters when write is idempotent")
        void should_notIncrementCreatedOrUpdatedCounter_when_writeIsIdempotent() throws InterruptedException {
            LoadBalancerRequest req = new LoadBalancerRequest("val".getBytes(), "text/plain", 1L, null);
            cacheService.write("no-persist", req); // CREATED
            cacheService.write("no-persist", req); // IDEMPOTENT
            assertThat(counterFor("cache_operations_total", "operation", "write", "result", "created").count())
                    .isEqualTo(1.0);
            assertThat(counterFor("cache_operations_total", "operation", "write", "result", "updated").count())
                    .isZero();
        }

        @Test
        @DisplayName("should accumulate created counter across multiple distinct new keys")
        void should_accumulateCreatedCounter_when_multipleNewKeys() throws InterruptedException {
            cacheService.write("a", new LoadBalancerRequest("v".getBytes(), "text/plain", 1L, null));
            cacheService.write("b", new LoadBalancerRequest("v".getBytes(), "text/plain", 1L, null));
            cacheService.write("c", new LoadBalancerRequest("v".getBytes(), "text/plain", 1L, null));
            assertThat(counterFor("cache_operations_total", "operation", "write", "result", "created").count())
                    .isEqualTo(3.0);
        }

        @Test
        @DisplayName("all write counters start at 0 before any write operations")
        void should_startAllWriteCountersAtZero_when_noWritesHaveOccurred() {
            assertThat(counterFor("cache_operations_total", "operation", "write", "result", "created").count()).isZero();
            assertThat(counterFor("cache_operations_total", "operation", "write", "result", "updated").count()).isZero();
            assertThat(counterFor("cache_operations_total", "operation", "write", "result", "conflict").count()).isZero();
            assertThat(counterFor("cache_operations_total", "operation", "write", "result", "idempotent").count()).isZero();
        }
    }

    @Nested
    @DisplayName("Metrics — US-7.1 MeterRegistry constructor contract")
    class MetricsRegistryContractTests {

        @Test
        @DisplayName("should throw NullPointerException when MeterRegistry is null")
        void should_throwNullPointerException_when_meterRegistryIsNull() {
            ConcurrentMapCacheStore cacheStore = new ConcurrentMapCacheStore(store);
            DefaultCacheWritePolicy writePolicy = new DefaultCacheWritePolicy();
            LazyExpiringReadPolicy readPolicy = new LazyExpiringReadPolicy();
            assertThrows(NullPointerException.class, () -> new CacheServiceImpl(
                    cacheStore, eventPublisher, ttlService, evictionStrategy,
                    writePolicy, readPolicy, testTimeProvider,
                    walManager, null));
        }

        @Test
        @DisplayName("should register counters with correct names and tags upon construction")
        void should_registerCountersWithCorrectNamesAndTags_when_constructed() {
            assertThat(meterRegistry.find("cache_operations_total").tags("operation", "read", "result", "hit").counter()).isNotNull();
            assertThat(meterRegistry.find("cache_operations_total").tags("operation", "read", "result", "miss").counter()).isNotNull();
            assertThat(meterRegistry.find("cache_operations_total").tags("operation", "write", "result", "created").counter()).isNotNull();
            assertThat(meterRegistry.find("cache_operations_total").tags("operation", "write", "result", "updated").counter()).isNotNull();
            assertThat(meterRegistry.find("cache_operations_total").tags("operation", "write", "result", "conflict").counter()).isNotNull();
            assertThat(meterRegistry.find("cache_operations_total").tags("operation", "write", "result", "idempotent").counter()).isNotNull();
        }
    }

    @Nested
    @DisplayName("WAL failure handling")
    class WalFailureTests {

        @Test
        @DisplayName("should throw WalWriteException when WAL logPut throws IOException")
        void should_throwWalWriteException_when_walLogPutThrowsIOException() throws Exception {
            doThrow(new IOException("disk full"))
                    .when(walManager).logPut(anyString(), any(), anyString(), anyLong(), any());

            LoadBalancerRequest request = new LoadBalancerRequest("value".getBytes(), "text/plain", 1L, null);

            assertThrows(CacheServiceImpl.WalWriteException.class,
                    () -> cacheService.write("wal-key", request));
        }

        @Test
        @DisplayName("should throw WalWriteException when WAL logPut throws IllegalStateException")
        void should_throwWalWriteException_when_walLogPutThrowsIllegalStateException() throws Exception {
            doThrow(new IllegalStateException("WAL closed"))
                    .when(walManager).logPut(anyString(), any(), anyString(), anyLong(), any());

            LoadBalancerRequest request = new LoadBalancerRequest("value".getBytes(), "text/plain", 1L, null);

            assertThrows(CacheServiceImpl.WalWriteException.class,
                    () -> cacheService.write("wal-key2", request));
        }
    }
}
