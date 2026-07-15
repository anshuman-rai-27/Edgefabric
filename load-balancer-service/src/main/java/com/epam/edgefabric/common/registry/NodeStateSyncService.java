package com.epam.edgefabric.common.registry;

import com.epam.edgefabric.common.dto.RegisteredCacheNodeResponse;
import com.epam.edgefabric.common.event.NodeAddedEvent;
import com.epam.edgefabric.common.event.NodeRemovedEvent;
import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.consistenthashing.ConsistentHashRing;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Periodically reconciles the local hash ring with the Service Registry.
 * Acts as a safety net for any MQTT events that were missed (e.g., broker hiccup).
 * Shared by load-balancer-service and rebalance-service.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class NodeStateSyncService {

    private final ConsistentHashRing<CacheNode> consistentHashRing;
    private final RestTemplate restTemplate;
    private final ApplicationEventPublisher eventPublisher;

    @Value("${service.registry.url}")
    private String serviceRegistryUrl;

    @Scheduled(fixedRateString = "${service.registry.sync.interval-ms:60000}")
    public void scheduledSync() {
        log.debug("Periodic sync triggered");
        try {
            syncNodes();
        } catch (RestClientException e) {
            log.debug("Periodic sync skipped — SR unreachable");
        }
    }

    public void syncNodes() {
        try {
            String url = serviceRegistryUrl + "/registry/nodes/registered-nodes";
            RegisteredCacheNodeResponse[] nodes = restTemplate.getForObject(url, RegisteredCacheNodeResponse[].class);
            if (nodes == null || nodes.length == 0) {
                log.info("No nodes found in Service Registry");
                return;
            }

            Map<String, CacheNode> registrySnapshot = Arrays.stream(nodes)
                    .map(node -> new CacheNode(node.getNodeId(), node.getHost(), node.getPort()))
                    .collect(Collectors.toMap(CacheNode::getNodeId, Function.identity()));

            Set<String> currentRingNodeIds = consistentHashRing.getAllNodeIds();

            registrySnapshot.forEach((nodeId, cacheNode) -> {
                if (!currentRingNodeIds.contains(nodeId)) {
                    eventPublisher.publishEvent(new NodeAddedEvent(this, cacheNode));
                    log.info("Sync: Published NodeAddedEvent for new node: {}", nodeId);
                }
            });

            currentRingNodeIds.stream()
                    .filter(nodeId -> !registrySnapshot.containsKey(nodeId))
                    .forEach(staleNodeId -> {
                        CacheNode cacheNode = new CacheNode(staleNodeId, "", 0);
                        eventPublisher.publishEvent(new NodeRemovedEvent(this, cacheNode));
                        log.info("Sync: Published NodeRemovedEvent for stale node: {}", staleNodeId);
                    });

            log.debug("Synced nodes: {}", registrySnapshot.keySet());
            log.info("State sync complete. {} nodes active.", registrySnapshot.size());

        } catch (RestClientException e) {
            log.error("Failed to fetch nodes from Service Registry at {}: {}",
                    serviceRegistryUrl, e.getMessage());
            throw e;
        }
    }
}

