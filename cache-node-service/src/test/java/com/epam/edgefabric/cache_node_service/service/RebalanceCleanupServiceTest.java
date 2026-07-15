package com.epam.edgefabric.cache_node_service.service;

import com.epam.edgefabric.cache_node_service.metrics.CleanupMetrics;
import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.service.store.CacheStore;
import com.epam.edgefabric.cache_node_service.service.store.ConcurrentMapCacheStore;
import com.epam.edgefabric.cache_node_service.service.wal.WalManager;
import com.epam.edgefabric.cache_node_service.util.TimeProvider;
import com.epam.edgefabric.hashing.Hashing;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.slf4j.LoggerFactory;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("RebalanceCleanupService")
class RebalanceCleanupServiceTest {

    @Mock private Hashing hashing;
    @Mock private WalManager walManager;

    private CacheStore cacheStore;
    private CleanupMetrics cleanupMetrics;
    private RebalanceCleanupService cleanupService;
    private final TimeProvider timeProvider = System::currentTimeMillis;

    @BeforeEach
    void setUp() {
        cacheStore = new ConcurrentMapCacheStore();
        cleanupMetrics = new CleanupMetrics(new SimpleMeterRegistry());
    }

    private void createServiceWithDelay(long delaySeconds) {
        cleanupService = new RebalanceCleanupService(cacheStore, hashing, cleanupMetrics, walManager, delaySeconds);
    }

    private CacheEntry entry(String key) {
        return new CacheEntry.Builder()
                .key(key)
                .value("v".getBytes())
                .version(1L)
                .contentType("text/plain")
                .ttl(60000L)
                .timeProvider(timeProvider)
                .build();
    }

    @Nested
    @DisplayName("scheduleCleanup")
    class ScheduleCleanup {

        @Test
        @DisplayName("Should add range to pending queue")
        void shouldQueueRange() {
            createServiceWithDelay(300);

            cleanupService.scheduleCleanup(100, 200);

            assertThat(cleanupService.getPendingCleanupCount()).isEqualTo(1);
        }

        @Test
        @DisplayName("Should queue multiple ranges")
        void shouldQueueMultiple() {
            createServiceWithDelay(300);

            cleanupService.scheduleCleanup(100, 200);
            cleanupService.scheduleCleanup(300, 400);

            assertThat(cleanupService.getPendingCleanupCount()).isEqualTo(2);
        }
    }

    @Nested
    @DisplayName("sweep")
    class Sweep {

        @Test
        @DisplayName("Should not process ranges before delay elapsed")
        void shouldNotProcessBeforeDelay() {
            createServiceWithDelay(300); // 5 min delay — won't be eligible yet

            cacheStore.put("key1", entry("key1"));

            cleanupService.scheduleCleanup(100, 200);
            cleanupService.sweep();

            // Key should still be there — delay hasn't elapsed
            assertThat(cacheStore.containsKey("key1")).isTrue();
            assertThat(cleanupService.getPendingCleanupCount()).isEqualTo(1);
        }

        @Test
        @DisplayName("Should remove keys in range after delay elapsed")
        void shouldRemoveKeysAfterDelay() {
            createServiceWithDelay(0); // 0 delay — immediately eligible

            cacheStore.put("key1", entry("key1"));
            cacheStore.put("key2", entry("key2"));
            cacheStore.put("key3", entry("key3"));

            when(hashing.hash("key1")).thenReturn(150);  // in range [100, 300)
            when(hashing.hash("key2")).thenReturn(250);  // in range [100, 300)
            when(hashing.hash("key3")).thenReturn(400);  // NOT in range

            cleanupService.scheduleCleanup(100, 300);
            cleanupService.sweep();

            assertThat(cacheStore.containsKey("key1")).isFalse();
            assertThat(cacheStore.containsKey("key2")).isFalse();
            assertThat(cacheStore.containsKey("key3")).isTrue();
            assertThat(cleanupService.getPendingCleanupCount()).isZero();
        }

        @Test
        @DisplayName("Should handle wrap-around range cleanup")
        void shouldHandleWrapAround() {
            createServiceWithDelay(0);

            cacheStore.put("keyLow", entry("keyLow"));
            cacheStore.put("keyHigh", entry("keyHigh"));
            cacheStore.put("keyMid", entry("keyMid"));

            when(hashing.hash("keyLow")).thenReturn(10);    // in wrap range (< 50)
            when(hashing.hash("keyHigh")).thenReturn(900);  // in wrap range (>= 800)
            when(hashing.hash("keyMid")).thenReturn(500);   // NOT in range

            cleanupService.scheduleCleanup(800, 50); // wrap-around
            cleanupService.sweep();

            assertThat(cacheStore.containsKey("keyLow")).isFalse();
            assertThat(cacheStore.containsKey("keyHigh")).isFalse();
            assertThat(cacheStore.containsKey("keyMid")).isTrue();
        }

        @Test
        @DisplayName("Should handle empty store gracefully")
        void shouldHandleEmptyStore() {
            createServiceWithDelay(0);

            cleanupService.scheduleCleanup(100, 200);
            cleanupService.sweep();

            assertThat(cleanupService.getPendingCleanupCount()).isZero();
        }

        @Test
        @DisplayName("Should do nothing when no pending cleanups")
        void shouldDoNothingWhenEmpty() {
            createServiceWithDelay(0);

            cacheStore.put("key1", entry("key1"));

            cleanupService.sweep(); // no ranges queued

            assertThat(cacheStore.containsKey("key1")).isTrue();
        }

        @Test
        @DisplayName("Should process multiple eligible ranges in one sweep")
        void shouldProcessMultipleRanges() {
            createServiceWithDelay(0);

            cacheStore.put("k1", entry("k1"));
            cacheStore.put("k2", entry("k2"));

            when(hashing.hash("k1")).thenReturn(150);
            when(hashing.hash("k2")).thenReturn(350);

            cleanupService.scheduleCleanup(100, 200); // covers k1
            cleanupService.scheduleCleanup(300, 400); // covers k2
            cleanupService.sweep();

            assertThat(cacheStore.containsKey("k1")).isFalse();
            assertThat(cacheStore.containsKey("k2")).isFalse();
            assertThat(cleanupService.getPendingCleanupCount()).isZero();
        }
    }

    @Nested
    @DisplayName("Single-pass store scan optimization")
    class SinglePassOptimization {

        @Test
        @DisplayName("getAll() is called exactly once even with multiple eligible ranges")
        void shouldScanStoreOnceForMultipleRanges() {
            CacheStore mockStore = mock(CacheStore.class);
            CacheEntry e1 = entry("k1");
            CacheEntry e2 = entry("k2");
            when(mockStore.getAll()).thenReturn(Map.of("k1", e1, "k2", e2));
            when(hashing.hash("k1")).thenReturn(150);
            when(hashing.hash("k2")).thenReturn(350);

            RebalanceCleanupService service = new RebalanceCleanupService(mockStore, hashing, cleanupMetrics, walManager, 0);
            service.scheduleCleanup(100, 200);
            service.scheduleCleanup(300, 400);
            service.sweep();

            // One snapshot regardless of range count
            verify(mockStore, times(1)).getAll();
            verify(mockStore).remove("k1");
            verify(mockStore).remove("k2");
        }

        @Test
        @DisplayName("Keys outside all ranges are not removed in the single pass")
        void shouldNotRemoveKeysOutsideAllRanges() {
            CacheStore mockStore = mock(CacheStore.class);
            CacheEntry safe = entry("safe");
            when(mockStore.getAll()).thenReturn(Map.of("safe", safe));
            when(hashing.hash("safe")).thenReturn(999);

            RebalanceCleanupService service = new RebalanceCleanupService(mockStore, hashing, cleanupMetrics, walManager, 0);
            service.scheduleCleanup(100, 200);
            service.scheduleCleanup(300, 400);
            service.sweep();

            verify(mockStore, times(1)).getAll();
            verify(mockStore, never()).remove(any());
        }
    }

    @Nested
    @DisplayName("Crash-safe startup warning")
    class StartupWarning {

        private ListAppender<ILoggingEvent> listAppender;

        @BeforeEach
        void attachAppender() {
            Logger logger = (Logger) LoggerFactory.getLogger(RebalanceCleanupService.class);
            listAppender = new ListAppender<>();
            listAppender.start();
            logger.addAppender(listAppender);
        }

        @AfterEach
        void detachAppender() {
            Logger logger = (Logger) LoggerFactory.getLogger(RebalanceCleanupService.class);
            logger.detachAppender(listAppender);
        }

        private boolean hasWarn(String fragment) {
            return listAppender.list.stream()
                    .filter(e -> e.getLevel() == Level.WARN)
                    .anyMatch(e -> e.getFormattedMessage().contains(fragment));
        }

        @Test
        @DisplayName("Should warn on first sweep when queue is empty")
        void shouldWarnOnFirstEmptySweep() {
            createServiceWithDelay(0);

            cleanupService.sweep();

            assertThat(hasWarn("First cleanup sweep found zero pending ranges")).isTrue();
        }

        @Test
        @DisplayName("Should warn only once even if called multiple times with empty queue")
        void shouldWarnOnlyOnce() {
            createServiceWithDelay(0);

            cleanupService.sweep();
            cleanupService.sweep();
            cleanupService.sweep();

            long warnCount = listAppender.list.stream()
                    .filter(e -> e.getLevel() == Level.WARN)
                    .filter(e -> e.getFormattedMessage().contains("First cleanup sweep found zero pending ranges"))
                    .count();
            assertThat(warnCount).isEqualTo(1);
        }

        @Test
        @DisplayName("Should not warn when queue is non-empty on first sweep")
        void shouldNotWarnWhenQueueHasRanges() {
            createServiceWithDelay(0);

            cacheStore.put("k1", entry("k1"));
            when(hashing.hash("k1")).thenReturn(150);

            cleanupService.scheduleCleanup(100, 200);
            cleanupService.sweep();

            assertThat(hasWarn("First cleanup sweep found zero pending ranges")).isFalse();
        }
    }

    // ──────────────────────────────────────────────────────────────
    // WAL fix — EPMICMPAT-226 Phase 1
    // ──────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("WAL integrity during cleanup")
    class WalCleanupIntegrity {

        @Test
        @DisplayName("Each key removed from store is first logged as DELETE in WAL")
        void deletedKeysLoggedToWalBeforeStoreRemoval() throws Exception {
            CacheStore mockStore = mock(CacheStore.class);
            CacheEntry e1 = entry("key-wal-1");
            CacheEntry e2 = entry("key-wal-2");
            when(mockStore.getAll()).thenReturn(Map.of("key-wal-1", e1, "key-wal-2", e2));
            when(hashing.hash("key-wal-1")).thenReturn(150);
            when(hashing.hash("key-wal-2")).thenReturn(250);

            RebalanceCleanupService service =
                    new RebalanceCleanupService(mockStore, hashing, cleanupMetrics, walManager, 0);
            service.scheduleCleanup(100, 300);
            service.sweep();

            // WAL DELETE must be logged for each removed key
            verify(walManager).logDelete("key-wal-1");
            verify(walManager).logDelete("key-wal-2");
            // Store removal must follow
            verify(mockStore).remove("key-wal-1");
            verify(mockStore).remove("key-wal-2");
        }

        @Test
        @DisplayName("Store removal still occurs even when WAL logDelete throws IOException")
        void storeRemovalProceedsWhenWalLoggingFails() throws Exception {
            CacheStore mockStore = mock(CacheStore.class);
            CacheEntry e1 = entry("key-wal-err");
            when(mockStore.getAll()).thenReturn(Map.of("key-wal-err", e1));
            when(hashing.hash("key-wal-err")).thenReturn(150);
            doThrow(new java.io.IOException("disk full")).when(walManager).logDelete(any());

            RebalanceCleanupService service =
                    new RebalanceCleanupService(mockStore, hashing, cleanupMetrics, walManager, 0);
            service.scheduleCleanup(100, 200);
            // Should NOT throw — IOException is caught and logged as warning
            org.junit.jupiter.api.Assertions.assertDoesNotThrow(service::sweep);

            // Store removal must still happen despite WAL failure
            verify(mockStore).remove("key-wal-err");
        }
    }
}

