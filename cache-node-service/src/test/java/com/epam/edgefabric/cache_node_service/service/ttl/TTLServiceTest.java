package com.epam.edgefabric.cache_node_service.service.ttl;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.service.eviction.EvictionStrategy;
import com.epam.edgefabric.cache_node_service.service.event.CacheEventPublisher;
import com.epam.edgefabric.cache_node_service.service.store.ConcurrentMapCacheStore;
import com.epam.edgefabric.cache_node_service.util.TestTimeProvider;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/**
 * Tests for TTLService — including US-7.1 Micrometer metrics.
 *
 * Metrics under test:
 *   - cache_evictions_total{reason=ttl}
 *   - cache_ttl_expired_total
 */
class TTLServiceTest {

    private MeterRegistry meterRegistry;
    private ConcurrentMapCacheStore cacheStore;
    private TTLBucketManager bucketManager;
    private CacheEventPublisher eventPublisher;
    private EvictionStrategy evictionStrategy;
    private TestTimeProvider timeProvider;
    private TTLService ttlService;

    @BeforeEach
    void setUp() {
        meterRegistry    = new SimpleMeterRegistry();
        cacheStore       = new ConcurrentMapCacheStore(new ConcurrentHashMap<>());
        bucketManager    = new TTLBucketManager(1000L);
        eventPublisher   = mock(CacheEventPublisher.class);
        evictionStrategy = mock(EvictionStrategy.class);
        timeProvider     = new TestTimeProvider();
        timeProvider.setCurrentTime(1_000_000L);

        ttlService = new TTLService(
                cacheStore, bucketManager, eventPublisher, evictionStrategy, timeProvider, meterRegistry);
    }

    // ── Helper ────────────────────────────────────────────────────────────────

    private CacheEntry expiredEntryInStore(String key) {
        CacheEntry entry = new CacheEntry.Builder()
                .key(key).value("data".getBytes()).contentType("text/plain")
                .version(1L).ttl(1000L).timeProvider(() -> 0L).build();
        cacheStore.put(key, entry);
        bucketManager.register(key, entry.getExpiresAt());
        return entry;
    }

    private Counter ttlEvictionCounter() {
        return meterRegistry.counter("cache_evictions_total", "reason", "ttl");
    }

    private Counter ttlExpiredTotalCounter() {
        return meterRegistry.counter("cache_ttl_expired_total");
    }

    // ── US-7.1 Metrics — cache_evictions_total{reason=ttl} ───────────────────

    @Nested
    @DisplayName("Metrics — US-7.1 cache_evictions_total{reason=ttl} — happy path")
    class TtlEvictionCounterHappyPath {

        @Test
        @DisplayName("should increment ttl eviction counter by 1 when a single key expires")
        void should_incrementTtlEvictionCounter_when_singleKeyExpires() {
            expiredEntryInStore("expired-1");
            timeProvider.setCurrentTime(2_000_000L);
            ttlService.processExpiredEntries();
            assertThat(ttlEvictionCounter().count()).isEqualTo(1.0);
        }

        @Test
        @DisplayName("should increment ttl eviction counter by batch count when multiple keys expire in one tick")
        void should_incrementTtlEvictionCounterByBatchCount_when_multipleKeysExpireInOneTick() {
            expiredEntryInStore("batch-1");
            expiredEntryInStore("batch-2");
            expiredEntryInStore("batch-3");
            timeProvider.setCurrentTime(2_000_000L);
            ttlService.processExpiredEntries();
            assertThat(ttlEvictionCounter().count()).isEqualTo(3.0);
        }

        @Test
        @DisplayName("should accumulate ttl eviction counter across multiple ticks")
        void should_accumulateTtlEvictionCounter_when_multipleTicksEachExpireSomeKeys() {
            // tick 1: expire 2
            expiredEntryInStore("tick1-a");
            expiredEntryInStore("tick1-b");
            timeProvider.setCurrentTime(2_000_000L);
            ttlService.processExpiredEntries();

            // tick 2: expire 1 more
            CacheEntry freshExpired = new CacheEntry.Builder()
                    .key("tick2-a").value("v".getBytes()).contentType("text/plain")
                    .version(1L).ttl(1L).timeProvider(() -> 0L).build();
            cacheStore.put("tick2-a", freshExpired);
            bucketManager.register("tick2-a", freshExpired.getExpiresAt());
            ttlService.processExpiredEntries();

            assertThat(ttlEvictionCounter().count()).isEqualTo(3.0);
        }
    }

    // ── cache_ttl_expired_total ───────────────────────────────────────────────

    @Nested
    @DisplayName("Metrics — US-7.1 cache_ttl_expired_total counter")
    class TtlExpiredTotalCounterTests {

        @Test
        @DisplayName("should register cache_ttl_expired_total counter upon construction")
        void should_registerTtlExpiredTotalCounter_when_constructed() {
            assertThat(meterRegistry.find("cache_ttl_expired_total").counter()).isNotNull();
        }

        @Test
        @DisplayName("should reflect totalExpiredCount value after processExpiredEntries runs")
        void should_reflectTotalExpiredCount_when_processExpiredEntriesRuns() {
            expiredEntryInStore("cnt-1");
            expiredEntryInStore("cnt-2");
            timeProvider.setCurrentTime(2_000_000L);
            ttlService.processExpiredEntries();
            assertThat(ttlExpiredTotalCounter().count()).isEqualTo(2.0);
            assertThat(ttlService.getTotalExpiredCount()).isEqualTo(2L);
        }
    }

    // ── Boundary values ───────────────────────────────────────────────────────

    @Nested
    @DisplayName("Metrics — US-7.1 boundary values")
    class BoundaryValueTests {

        @Test
        @DisplayName("ttl eviction counter should start at 0 before any tick")
        void should_startAtZero_when_noExpirationsHaveOccurred() {
            assertThat(ttlEvictionCounter().count()).isZero();
        }

        @Test
        @DisplayName("should NOT increment ttl eviction counter when no keys are expired")
        void should_notIncrementTtlEvictionCounter_when_noExpiredKeysExist() {
            CacheEntry live = new CacheEntry.Builder()
                    .key("live").value("v".getBytes()).contentType("text/plain")
                    .version(1L).ttl(60_000L).timeProvider(timeProvider).build();
            cacheStore.put("live", live);
            ttlService.processExpiredEntries();
            assertThat(ttlEvictionCounter().count()).isZero();
        }

        @Test
        @DisplayName("should NOT increment ttl counter when expired key is no longer in the store")
        void should_notIncrementTtlCounter_when_expiredKeyAlreadyRemovedFromStore() {
            // bucket knows key but store does not contain it → ghost key scenario
            bucketManager.register("ghost", 500L);
            timeProvider.setCurrentTime(2_000_000L);
            ttlService.processExpiredEntries();
            assertThat(ttlEvictionCounter().count()).isZero();
        }
    }

    // ── MeterRegistry constructor contract ────────────────────────────────────

    @Nested
    @DisplayName("Metrics — US-7.1 MeterRegistry constructor contract")
    class RegistryInjectionTests {

        @Test
        @DisplayName("should throw NullPointerException when MeterRegistry is null")
        void should_throwNullPointerException_when_meterRegistryIsNull() {
            assertThrows(NullPointerException.class, () -> new TTLService(
                    cacheStore, bucketManager, eventPublisher, evictionStrategy, timeProvider, null));
        }

        @Test
        @DisplayName("should register ttl eviction counter upon construction")
        void should_registerTtlEvictionCounter_when_constructed() {
            assertThat(meterRegistry.find("cache_evictions_total").tags("reason", "ttl").counter()).isNotNull();
        }
    }

    // ── Exception resilience ─────────────────────────────────────────────────

    @Nested
    @DisplayName("Metrics — US-7.1 exception handling — counter resilience")
    class ExceptionResilienceTests {

        @Test
        @DisplayName("should not increment ttl eviction counter when bucket manager throws")
        void should_notIncrementTtlCounter_when_bucketManagerThrows() {
            TTLBucketManager failingBucket = mock(TTLBucketManager.class);
            when(failingBucket.collectExpired(anyLong())).thenThrow(new RuntimeException("bucket failure"));

            TTLService faultService = new TTLService(
                    cacheStore, failingBucket, eventPublisher, evictionStrategy, timeProvider, meterRegistry);

            assertDoesNotThrow(faultService::processExpiredEntries);
            assertThat(meterRegistry.counter("cache_evictions_total", "reason", "ttl").count()).isZero();
        }
    }
}
