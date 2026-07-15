package com.epam.edgefabric.cache_node_service.controller;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.model.KeyPageResponse;
import com.epam.edgefabric.cache_node_service.model.PushRangeRequest;
import com.epam.edgefabric.cache_node_service.model.PushRangeStatusResponse;
import com.epam.edgefabric.cache_node_service.service.CacheService;
import com.epam.edgefabric.cache_node_service.service.PushRangeService;
import com.epam.edgefabric.cache_node_service.service.RebalanceCleanupService;
import com.epam.edgefabric.cache_node_service.util.TimeProvider;
import com.epam.edgefabric.hashing.Hashing;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;

import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("RebalanceInternalController")
class RebalanceInternalControllerTest {

    @Mock private CacheService cacheService;
    @Mock private Hashing hashing;
    @Mock private RebalanceCleanupService cleanupService;
    @Mock private PushRangeService pushRangeService;

    private RebalanceInternalController controller;
    private final TimeProvider timeProvider = System::currentTimeMillis;

    @BeforeEach
    void setUp() {
        controller = new RebalanceInternalController(cacheService, hashing, cleanupService, pushRangeService);
    }

    private CacheEntry createEntry(String key, byte[] value, long version) {
        return new CacheEntry.Builder()
                .key(key)
                .value(value)
                .version(version)
                .contentType("text/plain")
                .ttl(60000L)
                .timeProvider(timeProvider)
                .build();
    }


    @Nested
    @DisplayName("GET /internal/rebalance/keys")
    class GetKeysInRange {

        @Test
        @DisplayName("Should return keys whose hash falls in normal range")
        void shouldReturnKeysInNormalRange() {
            Map<String, CacheEntry> store = new LinkedHashMap<>();
            store.put("key1", createEntry("key1", "v1".getBytes(), 1));
            store.put("key2", createEntry("key2", "v2".getBytes(), 1));
            store.put("key3", createEntry("key3", "v3".getBytes(), 1));
            when(cacheService.getStore()).thenReturn(store);

            // key1 hash=100, key2 hash=250, key3 hash=400
            when(hashing.hash("key1")).thenReturn(100);
            when(hashing.hash("key2")).thenReturn(250);
            when(hashing.hash("key3")).thenReturn(400);

            ResponseEntity<KeyPageResponse> response = controller.getKeysInRange(50, 300, 0, 1000);

            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getBody().getKeys()).containsExactlyInAnyOrder("key1", "key2");
            assertThat(response.getBody().isHasMore()).isFalse();
        }

        @Test
        @DisplayName("Should return empty list when no keys match")
        void shouldReturnEmptyWhenNoMatch() {
            Map<String, CacheEntry> store = Map.of("key1", createEntry("key1", "v".getBytes(), 1));
            when(cacheService.getStore()).thenReturn(store);
            when(hashing.hash("key1")).thenReturn(500);

            ResponseEntity<KeyPageResponse> response = controller.getKeysInRange(0, 100, 0, 1000);

            assertThat(response.getBody().getKeys()).isEmpty();
        }

        @Test
        @DisplayName("Should handle wrap-around range (start > end)")
        void shouldHandleWrapAround() {
            Map<String, CacheEntry> store = new LinkedHashMap<>();
            store.put("keyLow", createEntry("keyLow", "v".getBytes(), 1));
            store.put("keyHigh", createEntry("keyHigh", "v".getBytes(), 1));
            store.put("keyMid", createEntry("keyMid", "v".getBytes(), 1));
            when(cacheService.getStore()).thenReturn(store);

            // keyLow hash=10 (in wrap range <50), keyHigh hash=900 (in wrap range >=800), keyMid hash=500 (NOT in range)
            when(hashing.hash("keyLow")).thenReturn(10);
            when(hashing.hash("keyHigh")).thenReturn(900);
            when(hashing.hash("keyMid")).thenReturn(500);

            // Wrap-around range: hash >= 800 OR hash < 50
            ResponseEntity<KeyPageResponse> response = controller.getKeysInRange(800, 50, 0, 1000);

            assertThat(response.getBody().getKeys()).containsExactlyInAnyOrder("keyLow", "keyHigh");
        }

        @Test
        @DisplayName("Should handle empty store")
        void shouldHandleEmptyStore() {
            when(cacheService.getStore()).thenReturn(Map.of());

            ResponseEntity<KeyPageResponse> response = controller.getKeysInRange(0, 100, 0, 1000);

            assertThat(response.getBody().getKeys()).isEmpty();
        }

        @Test
        @DisplayName("Should handle negative hash values via unsigned conversion")
        void shouldHandleNegativeHash() {
            Map<String, CacheEntry> store = Map.of("key1", createEntry("key1", "v".getBytes(), 1));
            when(cacheService.getStore()).thenReturn(store);
            when(hashing.hash("key1")).thenReturn(-1); // Unsigned: 4294967295

            // Range that includes the unsigned value of -1
            ResponseEntity<KeyPageResponse> response = controller.getKeysInRange(4294967290L, 4294967296L, 0, 1000);

            assertThat(response.getBody().getKeys()).contains("key1");
        }

        @Test
        @DisplayName("Should paginate — offset skips earlier keys, hasMore true when more remain")
        void shouldPaginate() {
            Map<String, CacheEntry> store = new LinkedHashMap<>();
            store.put("key1", createEntry("key1", "v".getBytes(), 1));
            store.put("key2", createEntry("key2", "v".getBytes(), 1));
            store.put("key3", createEntry("key3", "v".getBytes(), 1));
            when(cacheService.getStore()).thenReturn(store);
            when(hashing.hash("key1")).thenReturn(100);
            when(hashing.hash("key2")).thenReturn(200);
            when(hashing.hash("key3")).thenReturn(300);

            ResponseEntity<KeyPageResponse> page1 = controller.getKeysInRange(0, 400, 0, 2);
            assertThat(page1.getBody().getKeys()).hasSize(2);
            assertThat(page1.getBody().isHasMore()).isTrue();
            assertThat(page1.getBody().getNextOffset()).isEqualTo(2);

            ResponseEntity<KeyPageResponse> page2 = controller.getKeysInRange(0, 400, 2, 2);
            assertThat(page2.getBody().getKeys()).hasSize(1);
            assertThat(page2.getBody().isHasMore()).isFalse();
        }
    }

    @Nested
    @DisplayName("POST /internal/rebalance/data")
    class GetDataForKeys {

        @Test
        @DisplayName("Should return entry data for requested keys")
        void shouldReturnEntryData() {
            CacheEntry entry = createEntry("key1", "hello".getBytes(), 5);
            Map<String, CacheEntry> store = Map.of("key1", entry);
            when(cacheService.getStore()).thenReturn(store);

            ResponseEntity<Map<String, Map<String, Object>>> response =
                    controller.getDataForKeys(List.of("key1"));

            assertThat(response.getBody()).containsKey("key1");
            Map<String, Object> data = response.getBody().get("key1");
            assertThat(data)
                    .containsEntry("value", Base64.getEncoder().encodeToString("hello".getBytes()))
                    .containsEntry("version", 5L)
                    .containsEntry("contentType", "text/plain")
                    .containsEntry("ttl", 60000L);
        }

        @Test
        @DisplayName("Should skip keys not found in store")
        void shouldSkipMissingKeys() {
            when(cacheService.getStore()).thenReturn(Map.of());

            ResponseEntity<Map<String, Map<String, Object>>> response =
                    controller.getDataForKeys(List.of("missing"));

            assertThat(response.getBody()).isEmpty();
        }

        @Test
        @DisplayName("Should handle null value in entry")
        void shouldHandleNullValue() {
            // CacheEntry requires non-null value, so we test with empty byte array
            CacheEntry entry = createEntry("key1", new byte[0], 1);
            Map<String, CacheEntry> store = Map.of("key1", entry);
            when(cacheService.getStore()).thenReturn(store);

            ResponseEntity<Map<String, Map<String, Object>>> response =
                    controller.getDataForKeys(List.of("key1"));

            assertThat(response.getBody()).containsKey("key1");
            assertThat(response.getBody().get("key1")).containsEntry("value", Base64.getEncoder().encodeToString(new byte[0]));
        }

        @Test
        @DisplayName("Should return multiple entries")
        void shouldReturnMultiple() {
            Map<String, CacheEntry> store = new LinkedHashMap<>();
            store.put("k1", createEntry("k1", "v1".getBytes(), 1));
            store.put("k2", createEntry("k2", "v2".getBytes(), 2));
            when(cacheService.getStore()).thenReturn(store);

            ResponseEntity<Map<String, Map<String, Object>>> response =
                    controller.getDataForKeys(List.of("k1", "k2"));

            assertThat(response.getBody()).hasSize(2);
        }
    }

    @Nested
    @DisplayName("POST /internal/rebalance/ack")
    class AcknowledgeRange {

        @Test
        @DisplayName("Should acknowledge range and schedule cleanup")
        void shouldAcknowledgeAndScheduleCleanup() {
            ResponseEntity<Map<String, String>> response = controller.acknowledgeRange(100, 200);

            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getBody()).containsEntry("status", "acknowledged");
            assertThat(response.getBody()).containsEntry("rangeStart", "100");
            assertThat(response.getBody()).containsEntry("rangeEnd", "200");
            verify(cleanupService).scheduleCleanup(100, 200);
        }

        @Test
        @DisplayName("Should schedule cleanup for wrap-around range")
        void shouldScheduleCleanupForWrapAround() {
            controller.acknowledgeRange(900, 50);

            verify(cleanupService).scheduleCleanup(900, 50);
        }
    }

    // ──────────────────────────────────────────────────────────────
    // POST /internal/rebalance/push-range  (Phase 1 — EPMICMPAT-226)
    // ──────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("POST /internal/rebalance/push-range")
    class PushRange {

        @Test
        @DisplayName("Should return 202 Accepted with taskId")
        void shouldReturn202WithTaskId() {
            when(pushRangeService.submitPushRange(any(PushRangeRequest.class))).thenReturn("task-xyz");

            PushRangeRequest req = new PushRangeRequest("host2", 8082, 0L, 1000L);
            ResponseEntity<Map<String, String>> response = controller.pushRange(req);

            assertThat(response.getStatusCode().value()).isEqualTo(202);
            assertThat(response.getBody()).containsEntry("taskId", "task-xyz");
            verify(pushRangeService).submitPushRange(req);
        }

        @Test
        @DisplayName("Should delegate to pushRangeService with exact request")
        void shouldDelegateToPushRangeService() {
            PushRangeRequest req = new PushRangeRequest("node-target", 9000, 500L, 1500L);
            when(pushRangeService.submitPushRange(req)).thenReturn("task-abc");

            controller.pushRange(req);

            verify(pushRangeService).submitPushRange(req);
        }
    }

    // ──────────────────────────────────────────────────────────────
    // GET /internal/rebalance/push-status/{taskId}  (Phase 1 — EPMICMPAT-226)
    // ──────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("GET /internal/rebalance/push-status/{taskId}")
    class PushStatus {

        @Test
        @DisplayName("Should return 200 with status when task exists — COMPLETED")
        void shouldReturn200WhenCompleted() {
            PushRangeStatusResponse statusResponse =
                    new PushRangeStatusResponse("task-123", "COMPLETED", 42, null);
            when(pushRangeService.getStatus("task-123")).thenReturn(statusResponse);

            ResponseEntity<PushRangeStatusResponse> response = controller.pushStatus("task-123");

            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getBody().status()).isEqualTo("COMPLETED");
            assertThat(response.getBody().keysTransferred()).isEqualTo(42);
            assertThat(response.getBody().taskId()).isEqualTo("task-123");
        }

        @Test
        @DisplayName("Should return 200 with status when task is IN_PROGRESS")
        void shouldReturn200WhenInProgress() {
            PushRangeStatusResponse statusResponse =
                    new PushRangeStatusResponse("task-456", "IN_PROGRESS", 10, null);
            when(pushRangeService.getStatus("task-456")).thenReturn(statusResponse);

            ResponseEntity<PushRangeStatusResponse> response = controller.pushStatus("task-456");

            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getBody().status()).isEqualTo("IN_PROGRESS");
        }

        @Test
        @DisplayName("Should return 404 when taskId is unknown")
        void shouldReturn404WhenUnknown() {
            when(pushRangeService.getStatus("unknown-task")).thenReturn(null);

            ResponseEntity<PushRangeStatusResponse> response = controller.pushStatus("unknown-task");

            assertThat(response.getStatusCode().value()).isEqualTo(404);
            assertThat(response.getBody()).isNull();
        }

        @Test
        @DisplayName("Should return 200 with error message when FAILED")
        void shouldReturn200WhenFailed() {
            PushRangeStatusResponse statusResponse =
                    new PushRangeStatusResponse("task-err", "FAILED", 0, "OOM on source");
            when(pushRangeService.getStatus("task-err")).thenReturn(statusResponse);

            ResponseEntity<PushRangeStatusResponse> response = controller.pushStatus("task-err");

            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getBody().status()).isEqualTo("FAILED");
            assertThat(response.getBody().errorMessage()).isEqualTo("OOM on source");
        }
    }
}

