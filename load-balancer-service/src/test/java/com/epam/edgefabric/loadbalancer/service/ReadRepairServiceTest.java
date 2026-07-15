package com.epam.edgefabric.loadbalancer.service;

import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.common.model.CacheWriteResult;
import com.epam.edgefabric.common.model.StoredValue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReadRepairServiceTest {

    @Mock
    private CacheNodeClient cacheNodeClient;

    private ReadRepairService service;

    private CacheNode node;
    private CacheNode node2;

    private static final String KEY = "test-key";
    private static final long DEDUP_WINDOW_MS = 60_000;
    private static final int MAX_RETRY_ATTEMPTS = 3;

    @BeforeEach
    void setUp() {
        service = new ReadRepairService(
                cacheNodeClient, Runnable::run, DEDUP_WINDOW_MS, MAX_RETRY_ATTEMPTS,
                new SimpleMeterRegistry());

        node = new CacheNode("node1", "localhost", 8081);
        node2 = new CacheNode("node2", "localhost", 8082);
    }


    @Test
    @DisplayName("Should repair stale node")
    void shouldRepairStaleNode() {
        StoredValue staleValue = buildValue(1L);
        StoredValue latestValue = buildValue(5L);

        when(cacheNodeClient.read(node, KEY)).thenReturn(Optional.empty());
        when(cacheNodeClient.write(eq(node), eq(KEY), any()))
                .thenReturn(Optional.of(CacheWriteResult.UPDATED));

        service.repairIfNeeded(KEY,
                List.of(node),
                Map.of(node.getNodeId(), staleValue),
                latestValue);

        verify(cacheNodeClient).write(node, KEY, latestValue);
    }

    @Test
    @DisplayName("Should not repair up-to-date node")
    void shouldNotRepairUpToDateNode() {
        StoredValue latestValue = buildValue(5L);

        service.repairIfNeeded(KEY,
                List.of(node),
                Map.of(node.getNodeId(), latestValue),
                latestValue);

        verify(cacheNodeClient, never()).write(any(), any(), any());
    }

    @Test
    @DisplayName("Should repair node with missing data")
    void shouldRepairMissingNode() {
        StoredValue latestValue = buildValue(5L);

        when(cacheNodeClient.read(node, KEY)).thenReturn(Optional.empty());
        when(cacheNodeClient.write(eq(node), eq(KEY), any()))
                .thenReturn(Optional.of(CacheWriteResult.CREATED));

        service.repairIfNeeded(KEY,
                List.of(node),
                Map.of(),
                latestValue);

        verify(cacheNodeClient).write(node, KEY, latestValue);
    }

    @Test
    @DisplayName("Should only repair stale nodes, not fresh ones")
    void shouldOnlyRepairStaleNodes() {
        StoredValue staleValue = buildValue(1L);
        StoredValue latestValue = buildValue(5L);

        when(cacheNodeClient.read(node, KEY)).thenReturn(Optional.empty());
        when(cacheNodeClient.write(eq(node), eq(KEY), any()))
                .thenReturn(Optional.of(CacheWriteResult.UPDATED));

        service.repairIfNeeded(KEY,
                List.of(node, node2),
                Map.of(node.getNodeId(), staleValue,
                        node2.getNodeId(), latestValue),
                latestValue);

        verify(cacheNodeClient).write(eq(node), eq(KEY), any());
        verify(cacheNodeClient, never()).write(eq(node2), any(), any());
    }

    @Test
    @DisplayName("Should skip repair when node already up-to-date on read check")
    void shouldSkipRepairWhenNodeAlreadyUpToDate() {
        StoredValue staleValue = buildValue(1L);
        StoredValue latestValue = buildValue(5L);

        when(cacheNodeClient.read(node, KEY)).thenReturn(Optional.of(latestValue));

        service.repairIfNeeded(KEY,
                List.of(node),
                Map.of(node.getNodeId(), staleValue),
                latestValue);

        verify(cacheNodeClient, never()).write(any(), any(), any());
    }


    @Test
    @DisplayName("Should skip repair within dedup window")
    void shouldSkipRepairWithinDedupWindow() {
        StoredValue staleValue = buildValue(1L);
        StoredValue latestValue = buildValue(5L);

        when(cacheNodeClient.read(node, KEY)).thenReturn(Optional.empty());
        when(cacheNodeClient.write(eq(node), eq(KEY), any()))
                .thenReturn(Optional.of(CacheWriteResult.UPDATED));

        Map<String, StoredValue> responses = Map.of(node.getNodeId(), staleValue);

        service.repairIfNeeded(KEY, List.of(node), responses, latestValue);
        service.repairIfNeeded(KEY, List.of(node), responses, latestValue);

        // Write called only once — second call deduped
        verify(cacheNodeClient, times(1)).write(eq(node), eq(KEY), any());
    }


    @Test
    @DisplayName("Should queue pending repair when write fails")
    void shouldQueuePendingWhenWriteFails() throws Exception {
        StoredValue staleValue = buildValue(1L);
        StoredValue latestValue = buildValue(5L);

        when(cacheNodeClient.read(node, KEY)).thenReturn(Optional.empty());
        when(cacheNodeClient.write(eq(node), eq(KEY), any())).thenReturn(Optional.empty());

        service.repairIfNeeded(KEY,
                List.of(node),
                Map.of(node.getNodeId(), staleValue),
                latestValue);

        ConcurrentHashMap<String, ?> pending = getMap("pendingRepairs");
        assertFalse(pending.isEmpty());
        assertTrue(pending.containsKey("node1::test-key"));
    }

    @Test
    @DisplayName("Should resolve pending repair on retry success")
    void shouldResolvePendingOnRetrySuccess() throws Exception {
        StoredValue staleValue = buildValue(1L);
        StoredValue latestValue = buildValue(5L);

        when(cacheNodeClient.read(node, KEY)).thenReturn(Optional.empty());
        when(cacheNodeClient.write(eq(node), eq(KEY), any())).thenReturn(Optional.empty());

        service.repairIfNeeded(KEY,
                List.of(node),
                Map.of(node.getNodeId(), staleValue),
                latestValue);

        when(cacheNodeClient.write(eq(node), eq(KEY), any()))
                .thenReturn(Optional.of(CacheWriteResult.UPDATED));

        service.retryPendingRepairs();

        ConcurrentHashMap<String, ?> pending = getMap("pendingRepairs");
        assertTrue(pending.isEmpty());
    }

    @Test
    @DisplayName("Should give up after max retry attempts")
    void shouldGiveUpAfterMaxRetries() throws Exception {
        StoredValue staleValue = buildValue(1L);
        StoredValue latestValue = buildValue(5L);

        when(cacheNodeClient.read(node, KEY)).thenReturn(Optional.empty());
        when(cacheNodeClient.write(eq(node), eq(KEY), any())).thenReturn(Optional.empty());

        service.repairIfNeeded(KEY,
                List.of(node),
                Map.of(node.getNodeId(), staleValue),
                latestValue);

        for (int i = 0; i <= MAX_RETRY_ATTEMPTS; i++) {
            service.retryPendingRepairs();
        }

        ConcurrentHashMap<String, ?> pending = getMap("pendingRepairs");
        assertTrue(pending.isEmpty(), "Should have given up and removed pending entry");
    }


    @Test
    @DisplayName("Should clean up expired dedup entries")
    void shouldCleanupExpiredDedupEntries() throws Exception {
        ConcurrentHashMap<String, Long> recentRepairs = getMap("recentRepairs");
        recentRepairs.put("node1::test-key", System.currentTimeMillis() - DEDUP_WINDOW_MS - 1000);

        service.cleanupExpiredDeduplicationEntries();

        assertTrue(recentRepairs.isEmpty());
    }

    @Test
    @DisplayName("Should not clean up recent dedup entries")
    void shouldNotCleanupRecentDedupEntries() throws Exception {
        ConcurrentHashMap<String, Long> recentRepairs = getMap("recentRepairs");
        recentRepairs.put("node1::test-key", System.currentTimeMillis());

        service.cleanupExpiredDeduplicationEntries();

        assertFalse(recentRepairs.isEmpty());
    }


    private StoredValue buildValue(long version) {
        return StoredValue.builder()
                .data("data".getBytes())
                .contentType("text/plain")
                .version(version)
                .build();
    }


    private <K, V> ConcurrentHashMap<K, V> getMap(String fieldName) throws Exception {
        Field f = ReadRepairService.class.getDeclaredField(fieldName);
        f.setAccessible(true);
        return (ConcurrentHashMap<K, V>) f.get(service);
    }

    @Test
    @DisplayName("Should handle async repair exception gracefully")
    void shouldHandleAsyncRepairException() {
        StoredValue staleValue = buildValue(1L);
        StoredValue latestValue = buildValue(5L);

        when(cacheNodeClient.read(node, KEY))
                .thenThrow(new RuntimeException("Unexpected error"));

        assertDoesNotThrow(() -> service.repairIfNeeded(KEY,
                List.of(node),
                Map.of(node.getNodeId(), staleValue),
                latestValue));
    }
}