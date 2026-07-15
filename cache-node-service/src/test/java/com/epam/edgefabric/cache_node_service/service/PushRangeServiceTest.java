package com.epam.edgefabric.cache_node_service.service;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.model.PushRangeRequest;
import com.epam.edgefabric.cache_node_service.model.PushRangeStatusResponse;
import com.epam.edgefabric.cache_node_service.util.TimeProvider;
import com.epam.edgefabric.hashing.Hashing;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("PushRangeService")
class PushRangeServiceTest {

    @Mock private CacheService cacheService;
    @Mock private Hashing hashing;
    @Mock private RestTemplate restTemplate;
    @Mock private RebalanceCleanupService cleanupService;

    private PushRangeService pushRangeService;
    private final TimeProvider timeProvider = System::currentTimeMillis;

    @BeforeEach
    void setUp() {
        pushRangeService = new PushRangeService(cacheService, hashing, restTemplate, cleanupService);
    }

    private CacheEntry entry(String key) {
        return new CacheEntry.Builder()
                .key(key)
                .value("value".getBytes())
                .version(1L)
                .contentType("text/plain")
                .ttl(60000L)
                .timeProvider(timeProvider)
                .build();
    }

    private PushRangeRequest request(long start, long end) {
        return new PushRangeRequest("target-host", 8082, start, end);
    }

    // ──────────────────────────────────────────────────────────────
    // submitPushRange
    // ──────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("submitPushRange")
    class SubmitPushRange {

        @Test
        @DisplayName("Returns a non-null taskId immediately")
        void returnsTaskIdImmediately() {

            String taskId = pushRangeService.submitPushRange(request(0, 100));

            assertThat(taskId).isNotNull().isNotBlank();
        }

        @Test
        @DisplayName("Two submissions return distinct taskIds")
        void distinctTaskIds() {

            String id1 = pushRangeService.submitPushRange(request(0, 100));
            String id2 = pushRangeService.submitPushRange(request(100, 200));

            assertThat(id1).isNotEqualTo(id2);
        }
    }

    // ──────────────────────────────────────────────────────────────
    // getStatus
    // ──────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("getStatus")
    class GetStatus {

        @Test
        @DisplayName("Unknown taskId returns null")
        void unknownTaskIdReturnsNull() {
            assertThat(pushRangeService.getStatus("does-not-exist")).isNull();
        }

        @Test
        @DisplayName("Submitted taskId is initially IN_PROGRESS or COMPLETED")
        void submittedTaskIsVisible() {
            // Store returns empty map — task will complete immediately; we just verify it's tracked
            String taskId = pushRangeService.submitPushRange(request(0, 100));

            Awaitility.await()
                    .atMost(Duration.ofSeconds(3))
                    .pollInterval(Duration.ofMillis(10))
                    .untilAsserted(() -> assertThat(pushRangeService.getStatus(taskId))
                            .isNotNull()
                            .extracting(PushRangeStatusResponse::taskId)
                            .isEqualTo(taskId));
        }
    }

    // ──────────────────────────────────────────────────────────────
    // Async execution — happy path
    // ──────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("Async execution — happy path")
    class AsyncHappyPath {

        @Test
        @DisplayName("Keys in range are PUT to target; task becomes COMPLETED")
        void keysInRangePushedToTarget() {
            CacheEntry e = entry("k1");
            when(cacheService.getStore()).thenReturn(Map.of("k1", e));
            when(hashing.hash("k1")).thenReturn(50); // in range [0, 100)
            when(restTemplate.exchange(anyString(), eq(HttpMethod.PUT), any(), eq(Void.class)))
                    .thenReturn(new ResponseEntity<>(HttpStatus.OK));

            String taskId = pushRangeService.submitPushRange(request(0, 100));
            PushRangeStatusResponse status = awaitTerminal(taskId);

            assertThat(status.status()).isEqualTo("COMPLETED");
            assertThat(status.keysTransferred()).isEqualTo(1);
            verify(restTemplate).exchange(
                    contains("/cache/k1"), eq(HttpMethod.PUT), any(), eq(Void.class));
            verify(cleanupService).scheduleCleanup(0L, 100L);
        }

        @Test
        @DisplayName("Keys outside range are NOT pushed")
        void keysOutsideRangeNotPushed() {
            CacheEntry e = entry("k1");
            when(cacheService.getStore()).thenReturn(Map.of("k1", e));
            when(hashing.hash("k1")).thenReturn(500); // outside [0, 100)

            String taskId = pushRangeService.submitPushRange(request(0, 100));
            PushRangeStatusResponse status = awaitTerminal(taskId);

            assertThat(status.status()).isEqualTo("COMPLETED");
            assertThat(status.keysTransferred()).isZero();
            verify(restTemplate, never()).exchange(anyString(), any(), any(), eq(Void.class));
            verify(cleanupService).scheduleCleanup(0L, 100L);
        }

        @Test
        @DisplayName("Empty store completes immediately with 0 keys transferred")
        void emptyStoreCompletesImmediately() {
            when(cacheService.getStore()).thenReturn(Map.of());

            String taskId = pushRangeService.submitPushRange(request(0, 1000));
            PushRangeStatusResponse status = awaitTerminal(taskId);

            assertThat(status.status()).isEqualTo("COMPLETED");
            assertThat(status.keysTransferred()).isZero();
        }

        @Test
        @DisplayName("Multiple keys in range are all pushed")
        void multipleKeysPushed() {
            CacheEntry e1 = entry("k1");
            CacheEntry e2 = entry("k2");
            CacheEntry e3 = entry("k3");
            when(cacheService.getStore()).thenReturn(Map.of("k1", e1, "k2", e2, "k3", e3));
            when(hashing.hash("k1")).thenReturn(10);  // in [0, 100)
            when(hashing.hash("k2")).thenReturn(50);  // in [0, 100)
            when(hashing.hash("k3")).thenReturn(200); // outside
            when(restTemplate.exchange(anyString(), eq(HttpMethod.PUT), any(), eq(Void.class)))
                    .thenReturn(new ResponseEntity<>(HttpStatus.OK));

            String taskId = pushRangeService.submitPushRange(request(0, 100));
            PushRangeStatusResponse status = awaitTerminal(taskId);

            assertThat(status.status()).isEqualTo("COMPLETED");
            assertThat(status.keysTransferred()).isEqualTo(2);
        }
    }

    // ──────────────────────────────────────────────────────────────
    // Async execution — failure paths
    // ──────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("Async execution — failure paths")
    class AsyncFailurePaths {

        @Test
        @DisplayName("HTTP failure on one key marks task FAILED with error message")
        void singleKeyHttpFailureMarksFailed() {
            CacheEntry e = entry("key-bad");
            when(cacheService.getStore()).thenReturn(Map.of("key-bad", e));
            when(hashing.hash("key-bad")).thenReturn(50); // in range
            when(restTemplate.exchange(anyString(), eq(HttpMethod.PUT), any(), eq(Void.class)))
                    .thenThrow(new RestClientException("connection refused"));

            String taskId = pushRangeService.submitPushRange(request(0, 100));
            PushRangeStatusResponse status = awaitTerminal(taskId);

            assertThat(status.status()).isEqualTo("FAILED");
            assertThat(status.errorMessage()).isNotNull().contains("failed to push");
            // keysTransferred is 0 since the push failed
            assertThat(status.keysTransferred()).isZero();
            // cleanup is NOT scheduled on failure
            verify(cleanupService, never()).scheduleCleanup(anyLong(), anyLong());
        }

        @Test
        @DisplayName("Partial failure (some keys succeed, some fail) marks FAILED")
        void partialFailureMarksFailed() {
            CacheEntry e1 = entry("k-ok");
            CacheEntry e2 = entry("k-fail");
            when(cacheService.getStore()).thenReturn(Map.of("k-ok", e1, "k-fail", e2));
            when(hashing.hash("k-ok")).thenReturn(10);
            when(hashing.hash("k-fail")).thenReturn(20);
            when(restTemplate.exchange(contains("/cache/k-ok"), eq(HttpMethod.PUT), any(), eq(Void.class)))
                    .thenReturn(new ResponseEntity<>(HttpStatus.OK));
            when(restTemplate.exchange(contains("/cache/k-fail"), eq(HttpMethod.PUT), any(), eq(Void.class)))
                    .thenThrow(new RestClientException("timeout"));

            String taskId = pushRangeService.submitPushRange(request(0, 100));
            PushRangeStatusResponse status = awaitTerminal(taskId);

            assertThat(status.status()).isEqualTo("FAILED");
            assertThat(status.keysTransferred()).isEqualTo(1); // k-ok succeeded
            verify(cleanupService, never()).scheduleCleanup(anyLong(), anyLong());
        }
    }

    // ──────────────────────────────────────────────────────────────
    // Helper
    // ──────────────────────────────────────────────────────────────

    /** Polls getStatus until the task reaches a terminal state (COMPLETED/FAILED), 3s timeout. */
    private PushRangeStatusResponse awaitTerminal(String taskId) {
        Awaitility.await()
                .atMost(Duration.ofSeconds(3))
                .pollInterval(Duration.ofMillis(20))
                .until(() -> {
                    PushRangeStatusResponse s = pushRangeService.getStatus(taskId);
                    return s != null && !s.status().equals("IN_PROGRESS");
                });
        return pushRangeService.getStatus(taskId);
    }
}

