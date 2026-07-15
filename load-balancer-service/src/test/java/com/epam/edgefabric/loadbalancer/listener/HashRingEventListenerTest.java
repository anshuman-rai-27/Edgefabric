package com.epam.edgefabric.loadbalancer.listener;

import com.epam.edgefabric.consistenthashing.ConsistentHashRing;
import com.epam.edgefabric.common.event.NodeAddedEvent;
import com.epam.edgefabric.common.event.NodeRemovedEvent;
import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.loadbalancer.rebalance.tracking.RingStateTracker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class HashRingEventListenerTest {

    @Mock
    private ConsistentHashRing<CacheNode> consistentHashRing;

    @Mock
    private RingStateTracker ringStateTracker;

    private HashRingEventListener listener;

    @BeforeEach
    void setUp() {
        listener = new HashRingEventListener(consistentHashRing, ringStateTracker);
    }

    @Test
    @DisplayName("Should add node to hash ring when NodeAddedEvent is received")
    void shouldAddNodeOnNodeAddedEvent() {
        CacheNode cacheNode = new CacheNode("node-1", "localhost", 8081);
        NodeAddedEvent event = new NodeAddedEvent(this, cacheNode);

        listener.handleNodeAdded(event);

        verify(ringStateTracker).captureBeforeSnapshot();
        ArgumentCaptor<CacheNode> nodeCaptor = ArgumentCaptor.forClass(CacheNode.class);
        verify(consistentHashRing).addNode(nodeCaptor.capture());

        CacheNode captured = nodeCaptor.getValue();
        assertEquals("node-1", captured.getNodeId());
        assertEquals("localhost", captured.getHost());
        assertEquals(8081, captured.getPort());
    }

    @Test
    @DisplayName("Should remove node from hash ring when NodeRemovedEvent is received")
    void shouldRemoveNodeOnNodeRemovedEvent() {
        CacheNode cacheNode = new CacheNode("node-1", "localhost", 8081);
        NodeRemovedEvent event = new NodeRemovedEvent(this, cacheNode);

        listener.handleNodeRemoved(event);

        ArgumentCaptor<CacheNode> nodeCaptor = ArgumentCaptor.forClass(CacheNode.class);
        verify(consistentHashRing).removeNode(nodeCaptor.capture());

        assertEquals("node-1", nodeCaptor.getValue().getNodeId());
    }

    @Test
    @DisplayName("Should not call removeNode when NodeAddedEvent is received")
    void shouldNotRemoveOnAddEvent() {
        CacheNode cacheNode = new CacheNode("node-1", "localhost", 8081);
        NodeAddedEvent event = new NodeAddedEvent(this, cacheNode);

        listener.handleNodeAdded(event);

        verify(consistentHashRing).addNode(any());
        verify(consistentHashRing, never()).removeNode(any(CacheNode.class));
    }

    @Test
    @DisplayName("Should not call addNode when NodeRemovedEvent is received")
    void shouldNotAddOnRemoveEvent() {
        CacheNode cacheNode = new CacheNode("node-1", "localhost", 8081);
        NodeRemovedEvent event = new NodeRemovedEvent(this, cacheNode);

        listener.handleNodeRemoved(event);

        verify(consistentHashRing, never()).addNode(any());
        verify(consistentHashRing).removeNode(any(CacheNode.class));
    }

    @Test
    @DisplayName("Should handle multiple sequential events correctly")
    void shouldHandleMultipleEventsInSequence() {
        NodeAddedEvent addEvent1 = new NodeAddedEvent(this, new CacheNode("node-1", "localhost", 8081));
        NodeAddedEvent addEvent2 = new NodeAddedEvent(this, new CacheNode("node-2", "localhost", 8082));
        NodeRemovedEvent removeEvent = new NodeRemovedEvent(this, new CacheNode("node-1", "localhost", 8081));

        listener.handleNodeAdded(addEvent1);
        listener.handleNodeAdded(addEvent2);
        listener.handleNodeRemoved(removeEvent);

        verify(consistentHashRing, times(2)).addNode(any());
        verify(consistentHashRing, times(1)).removeNode(any(CacheNode.class));
    }
}

