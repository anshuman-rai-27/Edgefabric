package com.epam.edgefabric.serviceregistry.service.cachenodeservice;

import com.epam.edgefabric.serviceregistry.dto.CacheNodeRequest;
import com.epam.edgefabric.serviceregistry.dto.CacheNodeResponse;
import com.epam.edgefabric.serviceregistry.dto.NodeDeregistrationRequest;
import com.epam.edgefabric.serviceregistry.event.EventType;
import com.epam.edgefabric.serviceregistry.event.NodeEvent;
import com.epam.edgefabric.serviceregistry.model.cachenodemodel.CacheNodeRecord;
import com.epam.edgefabric.serviceregistry.repository.NodeRegistryRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Slf4j
@Service
public class NodeRegistryServiceImpl implements NodeRegistryService {

    private final NodeRegistryRepository nodeRegistry;
    private final NodeEventPublisher eventPublisher;

    public NodeRegistryServiceImpl(NodeRegistryRepository nodeRegistry,
                                   NodeEventPublisher eventPublisher) {
        this.nodeRegistry = nodeRegistry;
        this.eventPublisher = eventPublisher;
    }

    @Override
    public boolean registerNode(CacheNodeRequest request) {
        String nodeId = request.getNodeId();
        long incarnation = request.getIncarnation() != null ? request.getIncarnation() : 0L;

        CacheNodeRecord node = CacheNodeRecord.builder()
                .nodeId(nodeId)
                .host(request.getHost())
                .port(request.getPort())
                .incarnation(incarnation)
                .build();

        CacheNodeRecord existing = nodeRegistry.putIfAbsent(nodeId, node);
        if (existing == null) {
            log.info("Registered node '{}' at {}:{} (incarnation={})", nodeId, request.getHost(), request.getPort(), incarnation);
            publishAddedEvent(nodeId, request.getHost(), request.getPort());
            return true;
        }

        if (incarnation < existing.getIncarnation()) {
            log.warn("Ignoring stale registration for node '{}' (incoming incarnation={} < current incarnation={})",
                    nodeId, incarnation, existing.getIncarnation());
            return false;
        }

        boolean metadataChanged = !existing.getHost().equals(request.getHost())
                || !existing.getPort().equals(request.getPort())
                || incarnation > existing.getIncarnation();
        if (!metadataChanged) {
            log.debug("Node '{}' already registered with same metadata/incarnation — no-op", nodeId);
            return false;
        }

        nodeRegistry.put(nodeId, node);
        log.info("Updated node '{}' registration to {}:{} (incarnation {} -> {})",
                nodeId, request.getHost(), request.getPort(), existing.getIncarnation(), incarnation);
        publishAddedEvent(nodeId, request.getHost(), request.getPort());
        return false;
    }

    @Override
    public List<String> deregisterNodes(List<NodeDeregistrationRequest> requests) {
        if (requests == null || requests.isEmpty()) {
            return Collections.emptyList();
        }

        List<String> removed = new ArrayList<>();
        for (NodeDeregistrationRequest request : requests) {
            deregisterSingleNode(request, removed);
        }
        return Collections.unmodifiableList(removed);
    }

    /**
     * Attempts to deregister one node. Adds the nodeId to {@code removed} only when
     * the record was actually deleted (unknown node, stale incarnation and concurrent
     * updates are all silently skipped).
     */
    private void deregisterSingleNode(NodeDeregistrationRequest request, List<String> removed) {
        String nodeId = request.getNodeId();
        Integer requestIncarnation = request.getIncarnation();
        CacheNodeRecord current = nodeRegistry.get(nodeId);

        if (current == null) {
            log.debug("Deregister requested for unknown node '{}' — ignoring", nodeId);
            return;
        }

        if (requestIncarnation != null && requestIncarnation < current.getIncarnation()) {
            log.warn("Ignoring stale deregister for node '{}' (incoming incarnation={} < current incarnation={})",
                    nodeId, requestIncarnation, current.getIncarnation());
            return;
        }

        if (!nodeRegistry.remove(nodeId, current)) {
            log.debug("Deregister race for node '{}' — record changed before removal, skipping", nodeId);
            return;
        }

        log.info("Deregistered node '{}' (request incarnation={})", nodeId, requestIncarnation);
        removed.add(nodeId);
        eventPublisher.publishNodeEvent(NodeEvent.builder()
                .eventType(EventType.NODE_REMOVED)
                .nodeId(current.getNodeId())
                .host(current.getHost())
                .port(current.getPort())
                .build());
    }

    private void publishAddedEvent(String nodeId, String host, Integer port) {
        eventPublisher.publishNodeEvent(NodeEvent.builder()
                .eventType(EventType.NODE_ADDED)
                .nodeId(nodeId)
                .host(host)
                .port(port)
                .build());
    }

    @Override
    public List<CacheNodeResponse> getAllNodes() {
        return nodeRegistry.values()
                .stream()
                .map(node -> new CacheNodeResponse(
                        node.getNodeId(),
                        node.getHost(),
                        node.getPort()
                )).toList();
    }
}
