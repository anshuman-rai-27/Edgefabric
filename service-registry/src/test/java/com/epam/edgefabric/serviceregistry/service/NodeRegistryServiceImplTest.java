package com.epam.edgefabric.serviceregistry.service;


import com.epam.edgefabric.serviceregistry.dto.CacheNodeRequest;
import com.epam.edgefabric.serviceregistry.dto.CacheNodeResponse;
import com.epam.edgefabric.serviceregistry.dto.NodeDeregistrationRequest;
import com.epam.edgefabric.serviceregistry.event.EventType;
import com.epam.edgefabric.serviceregistry.event.NodeEvent;
import com.epam.edgefabric.serviceregistry.model.cachenodemodel.CacheNodeRecord;
import com.epam.edgefabric.serviceregistry.repository.InMemoryNodeRegistryRepository;
import com.epam.edgefabric.serviceregistry.repository.NodeRegistryRepository;
import com.epam.edgefabric.serviceregistry.service.cachenodeservice.NodeEventPublisher;
import com.epam.edgefabric.serviceregistry.service.cachenodeservice.NodeRegistryServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NodeRegistryServiceImplTest {

    @Mock
    private NodeEventPublisher eventPublisher;

    private NodeRegistryRepository nodeRegistry;
    private NodeRegistryServiceImpl service;

    @BeforeEach
    void setUp() {
        nodeRegistry = new InMemoryNodeRegistryRepository();
        service = new NodeRegistryServiceImpl(nodeRegistry, eventPublisher);
    }

    @Test
    void registerNode_addsNodeAndPublishesEvent() {
        service.registerNode(new CacheNodeRequest("node-1", "localhost", 8080));

        assertThat(nodeRegistry.containsKey("node-1")).isTrue();
        verify(eventPublisher).publishNodeEvent(argThat((NodeEvent e) -> e.getEventType() == EventType.NODE_ADDED));
    }

    @Test
    void registerNode_duplicateNode_returnsFalseWithoutPublishing() {
        service.registerNode(new CacheNodeRequest("node-1", "localhost", 8080));
        reset(eventPublisher);

        boolean result = service.registerNode(new CacheNodeRequest("node-1", "localhost", 8080));

        assertThat(result).isFalse();
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void registerNode_newerIncarnation_updatesExistingAndPublishesEvent() {
        service.registerNode(new CacheNodeRequest("node-1", "localhost", 8080, 1));
        reset(eventPublisher);

        boolean result = service.registerNode(new CacheNodeRequest("node-1", "10.10.0.5", 8085, 2));

        assertThat(result).isFalse();
        CacheNodeRecord updated = nodeRegistry.get("node-1");
        assertThat(updated).isNotNull();
        assertThat(updated.getHost()).isEqualTo("10.10.0.5");
        assertThat(updated.getPort()).isEqualTo(8085);
        assertThat(updated.getIncarnation()).isEqualTo(2);
        verify(eventPublisher).publishNodeEvent(argThat((NodeEvent e) -> e.getEventType() == EventType.NODE_ADDED));
    }

    @Test
    void deregisterNodes_nullOrEmpty_returnsEmptyWithoutPublishing() {
        assertThat(service.deregisterNodes(null)).isEmpty();
        assertThat(service.deregisterNodes(List.of())).isEmpty();
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void deregisterNodes_existingNode_removesAndPublishesEvent() {
        nodeRegistry.put("node-1", CacheNodeRecord.builder()
                .nodeId("node-1").host("localhost").port(8080).build());

        List<String> removed = service.deregisterNodes(
                List.of(new NodeDeregistrationRequest("node-1")));

        assertThat(removed).containsExactly("node-1");
        assertThat(nodeRegistry.containsKey("node-1")).isFalse();
        verify(eventPublisher).publishNodeEvent(argThat((NodeEvent e) -> e.getEventType() == EventType.NODE_REMOVED));
    }

    @Test
    void deregisterNodes_unknownNode_skippedWithoutPublishing() {
        List<String> removed = service.deregisterNodes(
                List.of(new NodeDeregistrationRequest("ghost")));

        assertThat(removed).isEmpty();
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void deregisterNodes_staleIncarnation_isIgnored() {
        nodeRegistry.put("node-1", CacheNodeRecord.builder()
                .nodeId("node-1").host("localhost").port(8080).incarnation(5).build());

        List<String> removed = service.deregisterNodes(
                List.of(new NodeDeregistrationRequest("node-1", 4)));

        assertThat(removed).isEmpty();
        assertThat(nodeRegistry.containsKey("node-1")).isTrue();
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void getAllNodes_returnsAllMappedResponses() {
        nodeRegistry.put("node-1", CacheNodeRecord.builder()
                .nodeId("node-1").host("localhost").port(8080).build());

        List<CacheNodeResponse> result = service.getAllNodes();

        assertThat(result).hasSize(1);
    }

    @Test
    void getAllNodes_emptyRegistry_returnsEmptyList() {
        assertThat(service.getAllNodes()).isEmpty();
    }
}