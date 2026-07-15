
package com.epam.edgefabric.loadbalancer.registry;

import com.epam.edgefabric.common.registry.NodeStateSyncService;
import com.epam.edgefabric.consistenthashing.ConsistentHashRing;
import com.epam.edgefabric.common.dto.RegisteredCacheNodeResponse;
import com.epam.edgefabric.common.event.NodeAddedEvent;
import com.epam.edgefabric.common.event.NodeRemovedEvent;
import com.epam.edgefabric.common.model.CacheNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NodeStateSyncServiceTest {

    @Mock
    private ConsistentHashRing<CacheNode> consistentHashRing;

    @Mock
    private RestTemplate restTemplate;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    private NodeStateSyncService nodeStateSyncService;

    @BeforeEach
    void setUp() throws Exception {
        nodeStateSyncService = new NodeStateSyncService(consistentHashRing, restTemplate, eventPublisher);
        setField(nodeStateSyncService, "serviceRegistryUrl", "http://localhost:8761");
    }

    @Test
    void shouldSyncNodesSuccessfully() {
        RegisteredCacheNodeResponse[] nodes = {
                new RegisteredCacheNodeResponse("node-1", "localhost", 8081),
                new RegisteredCacheNodeResponse("node-2", "localhost", 8082)
        };

        when(restTemplate.getForObject(anyString(), eq(RegisteredCacheNodeResponse[].class)))
                .thenReturn(nodes);

        when(consistentHashRing.getAllNodeIds()).thenReturn(Set.of());

        nodeStateSyncService.syncNodes();

        verify(restTemplate).getForObject(
                "http://localhost:8761/registry/nodes/registered-nodes",
                RegisteredCacheNodeResponse[].class
        );

        ArgumentCaptor<NodeAddedEvent> eventCaptor =
                ArgumentCaptor.forClass(NodeAddedEvent.class);

        verify(eventPublisher, times(2)).publishEvent(eventCaptor.capture());

        assertEquals(2, eventCaptor.getAllValues().size());
    }

    @Test
    @DisplayName("Should handle empty response from registry")
    void shouldHandleEmptyResponse() {
        when(restTemplate.getForObject(anyString(), eq(RegisteredCacheNodeResponse[].class)))
                .thenReturn(new RegisteredCacheNodeResponse[0]);

        nodeStateSyncService.syncNodes();

        verify(eventPublisher, never()).publishEvent(any(NodeAddedEvent.class));
    }

    @Test
    @DisplayName("Should handle null response from registry")
    void shouldHandleNullResponse() {
        when(restTemplate.getForObject(anyString(), eq(RegisteredCacheNodeResponse[].class)))
                .thenReturn(null);
        nodeStateSyncService.syncNodes();
        verify(eventPublisher, never()).publishEvent(any(NodeAddedEvent.class));
    }

    @Test
    @DisplayName("Should publish NodeRemovedEvent for stale nodes not in registry")
    void shouldRemoveStaleNodes() {
        RegisteredCacheNodeResponse[] nodes = {
                new RegisteredCacheNodeResponse("node-1", "localhost", 8081),
                new RegisteredCacheNodeResponse("node-2", "localhost", 8082)
        };
        when(restTemplate.getForObject(anyString(), eq(RegisteredCacheNodeResponse[].class)))
                .thenReturn(nodes);
        when(consistentHashRing.getAllNodeIds()).thenReturn(Set.of("node-1", "node-2", "node-3"));

        nodeStateSyncService.syncNodes();

        ArgumentCaptor<ApplicationEvent> eventCaptor = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(eventPublisher, times(1)).publishEvent(eventCaptor.capture());

        NodeRemovedEvent removeEvent = eventCaptor.getAllValues().stream()
                .filter(NodeRemovedEvent.class::isInstance)
                .map(NodeRemovedEvent.class::cast)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No NodeRemovedEvent found"));
        assertEquals("node-3", removeEvent.getCacheNode().getNodeId());
    }

    @Test
    @DisplayName("Should throw exception on REST client failure")
    void shouldThrowOnRestClientFailure() {
        when(restTemplate.getForObject(anyString(), eq(RegisteredCacheNodeResponse[].class)))
                .thenThrow(new RestClientException("Connection refused"));

        assertThrows(RestClientException.class, () -> nodeStateSyncService.syncNodes());
    }

    @Test
    void shouldPublishEventWithCorrectNodeDetails() {
        RegisteredCacheNodeResponse[] nodes = {
                new RegisteredCacheNodeResponse("node-1", "192.168.1.100", 9000)
        };

        when(restTemplate.getForObject(anyString(), eq(RegisteredCacheNodeResponse[].class)))
                .thenReturn(nodes);

        // IMPORTANT: make it NEW
        when(consistentHashRing.getAllNodeIds()).thenReturn(Set.of());

        nodeStateSyncService.syncNodes();

        ArgumentCaptor<NodeAddedEvent> eventCaptor =
                ArgumentCaptor.forClass(NodeAddedEvent.class);

        verify(eventPublisher).publishEvent(eventCaptor.capture());

        NodeAddedEvent capturedEvent = eventCaptor.getValue();

        assertEquals("node-1", capturedEvent.getCacheNode().getNodeId());
        assertEquals("192.168.1.100", capturedEvent.getCacheNode().getHost());
        assertEquals(9000, capturedEvent.getCacheNode().getPort());
    }

    private void setField(Object target, String fieldName, Object value) throws Exception {
        var field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }
}