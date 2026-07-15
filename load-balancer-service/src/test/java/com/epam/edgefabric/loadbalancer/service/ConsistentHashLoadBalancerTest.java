package com.epam.edgefabric.loadbalancer.service;

import com.epam.edgefabric.loadbalancer.exception.CacheValidationException;
import com.epam.edgefabric.loadbalancer.exception.ServiceUnavailableException;
import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.common.model.CacheWriteResult;
import com.epam.edgefabric.common.model.StoredValue;
import com.epam.edgefabric.loadbalancer.strategy.NodeSelectionStrategy;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.slf4j.MDC;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ConsistentHashLoadBalancerTest {

    @Mock
    private NodeSelectionStrategy nodeSelectionStrategy;

    @Mock
    private ReadRepairService readRepairService;

    @Mock
    private CacheNodeClient cacheNodeClient;

    private ConsistentHashLoadBalancer loadBalancer;

    private CacheNode node;

    private static final String KEY = "test-client:test-space:test-key";
    private static final String TEXT_PLAIN = "text/plain";

    @BeforeEach
    void setUp() {
        loadBalancer = new ConsistentHashLoadBalancer(
                nodeSelectionStrategy, readRepairService, cacheNodeClient, 60000L,
                Runnable::run, new SimpleMeterRegistry());
        node = new CacheNode("node1", "localhost", 8081);
    }

    @Test
    void shouldReadSuccessfully() {
        StoredValue value = StoredValue.builder()
                .data("test-data".getBytes())
                .contentType(TEXT_PLAIN)
                .version(1L)
                .build();

        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(node));
        when(cacheNodeClient.read(node, KEY)).thenReturn(Optional.of(value));

        Optional<StoredValue> result = loadBalancer.read(KEY);

        assertTrue(result.isPresent());
        assertArrayEquals("test-data".getBytes(), result.get().getData());
    }

    @Test
    void shouldThrowWhenNoNodesAvailableForRead() {
        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(Collections.emptyList());
        assertThrows(ServiceUnavailableException.class, () -> loadBalancer.read(KEY));
    }

    @Test
    void shouldReturnEmptyWhenKeyNotFoundOnReachableNode() {
        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(node));
        when(cacheNodeClient.read(node, KEY)).thenReturn(Optional.empty());

        Optional<StoredValue> result = loadBalancer.read(KEY);

        assertTrue(result.isEmpty());
    }

    @Test
    void shouldTriggerReadRepairAfterRead() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType(TEXT_PLAIN).version(1L).build();

        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(node));
        when(cacheNodeClient.read(node, KEY)).thenReturn(Optional.of(value));

        loadBalancer.read(KEY);

        verify(readRepairService).repairIfNeeded(eq(KEY), anyList(), anyMap(), any());
    }

    @Test
    void shouldReadWhenQuorumMetWithMultipleNodes() {
        CacheNode node2 = new CacheNode("node2", "localhost", 8082);
        CacheNode node3 = new CacheNode("node3", "localhost", 8083);

        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType(TEXT_PLAIN).version(1L).build();

        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(node, node2, node3));
        when(cacheNodeClient.read(node, KEY)).thenReturn(Optional.of(value));
        when(cacheNodeClient.read(node2, KEY)).thenReturn(Optional.of(value));
        when(cacheNodeClient.read(node3, KEY)).thenReturn(Optional.empty());

        Optional<StoredValue> result = loadBalancer.read(KEY);

        assertTrue(result.isPresent());
    }

    @Test
    void shouldReturnValueAndRepairWhenPartiallyReplicated() {
        CacheNode node2 = new CacheNode("node2", "localhost", 8082);
        CacheNode node3 = new CacheNode("node3", "localhost", 8083);

        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType(TEXT_PLAIN).version(1L).build();

        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(node, node2, node3));
        when(cacheNodeClient.read(node, KEY)).thenReturn(Optional.of(value));
        when(cacheNodeClient.read(node2, KEY)).thenReturn(Optional.empty());
        when(cacheNodeClient.read(node3, KEY)).thenReturn(Optional.empty());

        Optional<StoredValue> result = loadBalancer.read(KEY);

        assertTrue(result.isPresent());
        assertArrayEquals("data".getBytes(), result.get().getData());
        verify(readRepairService).repairIfNeeded(eq(KEY), anyList(), anyMap(), any());
    }


    @Test
    void shouldWriteAndReturnCreated() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType(TEXT_PLAIN).build();
        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(node));
        when(cacheNodeClient.write(eq(node), eq(KEY), any(StoredValue.class)))
                .thenReturn(Optional.of(CacheWriteResult.CREATED));

        assertEquals(CacheWriteResult.CREATED, loadBalancer.write(KEY, value));
    }

    @Test
    void shouldWriteAndReturnUpdated() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType(TEXT_PLAIN).build();

        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(node));
        when(cacheNodeClient.write(eq(node), eq(KEY), any(StoredValue.class)))
                .thenReturn(Optional.of(CacheWriteResult.UPDATED));

        assertEquals(CacheWriteResult.UPDATED, loadBalancer.write(KEY, value));
    }

    @Test
    void shouldStampVersionAndDefaultTtlOnWrite() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType(TEXT_PLAIN).build();

        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(node));
        when(cacheNodeClient.write(eq(node), eq(KEY), any(StoredValue.class)))
                .thenReturn(Optional.of(CacheWriteResult.CREATED));

        loadBalancer.write(KEY, value);

        ArgumentCaptor<StoredValue> captor = ArgumentCaptor.forClass(StoredValue.class);
        verify(cacheNodeClient).write(eq(node), eq(KEY), captor.capture());

        StoredValue written = captor.getValue();
        assertTrue(written.getVersion() > 0);
        assertEquals(60000L, written.getTtl());
    }

    @Test
    void shouldPreserveCustomTtlOnWrite() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType(TEXT_PLAIN).ttl(30000L).build();

        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(node));
        when(cacheNodeClient.write(eq(node), eq(KEY), any(StoredValue.class)))
                .thenReturn(Optional.of(CacheWriteResult.CREATED));

        loadBalancer.write(KEY, value);

        ArgumentCaptor<StoredValue> captor = ArgumentCaptor.forClass(StoredValue.class);
        verify(cacheNodeClient).write(eq(node), eq(KEY), captor.capture());

        assertEquals(30000L, captor.getValue().getTtl());
    }

    @Test
    void shouldReturnCreatedWhenAnyNodeCreated() {
        CacheNode node2 = new CacheNode("node2", "localhost", 8082);
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType(TEXT_PLAIN).build();

        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(node, node2));
        when(cacheNodeClient.write(eq(node), eq(KEY), any()))
                .thenReturn(Optional.of(CacheWriteResult.UPDATED));
        when(cacheNodeClient.write(eq(node2), eq(KEY), any()))
                .thenReturn(Optional.of(CacheWriteResult.CREATED));

        assertEquals(CacheWriteResult.CREATED, loadBalancer.write(KEY, value));
    }

    @Test
    void shouldThrowWhenNoNodesAvailableForWrite() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType(TEXT_PLAIN).build();

        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(Collections.emptyList());

        assertThrows(ServiceUnavailableException.class, () -> loadBalancer.write(KEY, value));
    }

    @Test
    void shouldThrowWhenWriteQuorumNotMet() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType(TEXT_PLAIN).build();

        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(node));
        when(cacheNodeClient.write(eq(node), eq(KEY), any(StoredValue.class)))
                .thenReturn(Optional.empty());

        assertThrows(ServiceUnavailableException.class, () -> loadBalancer.write(KEY, value));
    }

    @Test
    void shouldThrowWhenWriteQuorumNotMetWithMultipleNodes() {
        CacheNode node2 = new CacheNode("node2", "localhost", 8082);
        CacheNode node3 = new CacheNode("node3", "localhost", 8083);

        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType(TEXT_PLAIN).build();

        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(node, node2, node3));
        when(cacheNodeClient.write(eq(node), eq(KEY), any()))
                .thenReturn(Optional.of(CacheWriteResult.CREATED));
        when(cacheNodeClient.write(eq(node2), eq(KEY), any()))
                .thenReturn(Optional.empty());
        when(cacheNodeClient.write(eq(node3), eq(KEY), any()))
                .thenReturn(Optional.empty());

        assertThrows(ServiceUnavailableException.class, () -> loadBalancer.write(KEY, value));
    }


    @Test
    void shouldThrowWhenValueIsNull() {
        assertThrows(CacheValidationException.class, () -> loadBalancer.write(KEY, null));
    }

    @Test
    void shouldThrowWhenDataIsNull() {
        StoredValue value = StoredValue.builder().data(null).contentType(TEXT_PLAIN).build();

        assertThrows(CacheValidationException.class, () -> loadBalancer.write(KEY, value));
    }

    @Test
    void shouldThrowWhenValueTooLarge() {
        StoredValue value = StoredValue.builder()
                .data(new byte[3 * 1024 * 1024]).contentType(TEXT_PLAIN).build();

        assertThrows(CacheValidationException.class, () -> loadBalancer.write(KEY, value));
    }

    @Test
    void shouldPropagateCorrelationIdToNodeClientOnWrite() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType(TEXT_PLAIN).build();
        AtomicReference<String> capturedCorrelationId = new AtomicReference<>();

        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(node));
        when(cacheNodeClient.write(eq(node), eq(KEY), any(StoredValue.class)))
                .thenAnswer(inv -> {
                    capturedCorrelationId.set(MDC.get("correlationId"));
                    return Optional.of(CacheWriteResult.CREATED);
                });

        MDC.put("correlationId", "test-trace-write-001");
        try {
            loadBalancer.write(KEY, value);
        } finally {
            MDC.remove("correlationId");
        }

        assertEquals("test-trace-write-001", capturedCorrelationId.get());
    }

    @Test
    void shouldPropagateCorrelationIdToNodeClientOnRead() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType(TEXT_PLAIN).version(1L).build();
        AtomicReference<String> capturedCorrelationId = new AtomicReference<>();

        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(node));
        when(cacheNodeClient.read(node, KEY))
                .thenAnswer(inv -> {
                    capturedCorrelationId.set(MDC.get("correlationId"));
                    return Optional.of(value);
                });

        MDC.put("correlationId", "test-trace-read-001");
        try {
            loadBalancer.read(KEY);
        } finally {
            MDC.remove("correlationId");
        }

        assertEquals("test-trace-read-001", capturedCorrelationId.get());
    }

    @Test
    void shouldNotFailWhenCorrelationIdAbsentOnWrite() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType(TEXT_PLAIN).build();

        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(node));
        when(cacheNodeClient.write(eq(node), eq(KEY), any(StoredValue.class)))
                .thenReturn(Optional.of(CacheWriteResult.CREATED));

        MDC.remove("correlationId");
        assertDoesNotThrow(() -> loadBalancer.write(KEY, value));
    }

    @Test
    void shouldNotFailWhenCorrelationIdAbsentOnRead() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType(TEXT_PLAIN).version(1L).build();

        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(node));
        when(cacheNodeClient.read(node, KEY)).thenReturn(Optional.of(value));

        MDC.remove("correlationId");
        assertDoesNotThrow(() -> loadBalancer.read(KEY));
    }
}