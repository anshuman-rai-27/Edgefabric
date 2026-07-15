package com.epam.edgefabric.loadbalancer.listener;

import com.epam.edgefabric.consistenthashing.ConsistentHashRing;
import com.epam.edgefabric.common.event.NodeAddedEvent;
import com.epam.edgefabric.common.event.NodeRemovedEvent;
import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.loadbalancer.rebalance.tracking.RingStateTracker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;


@Service
@RequiredArgsConstructor
@Slf4j
public class HashRingEventListener {

    private final ConsistentHashRing<CacheNode> consistentHashRing;
    private final RingStateTracker ringStateTracker;

    @EventListener
    @Order(1) // Run before RebalanceCoordinator (Order 10) to capture snapshot BEFORE mutation
    public void handleNodeAdded(NodeAddedEvent event) {
        ringStateTracker.captureBeforeSnapshot();
        consistentHashRing.addNode(event.getCacheNode());
        log.info("EventListener: Added node to hash ring: {}", event.getCacheNode().getNodeId());
    }

    @EventListener
    @Order(1)
    public void handleNodeRemoved(NodeRemovedEvent event) {
        ringStateTracker.captureBeforeSnapshot();
        consistentHashRing.removeNode(event.getCacheNode());
        log.info("EventListener: Removed node from hash ring: {}", event.getCacheNode().getNodeId());
    }

}
