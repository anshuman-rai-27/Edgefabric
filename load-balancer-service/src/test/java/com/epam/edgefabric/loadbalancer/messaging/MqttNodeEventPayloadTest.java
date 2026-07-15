package com.epam.edgefabric.loadbalancer.messaging;

import com.epam.edgefabric.common.event.CacheState;
import com.epam.edgefabric.common.messaging.MqttNodeEventPayload;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MqttNodeEventPayloadTest {

    @Test
    @DisplayName("Should create payload with NODE_ADDED state")
    void shouldCreatePayloadWithNodeAddedState() {

        MqttNodeEventPayload payload = new MqttNodeEventPayload(CacheState.NODE_ADDED, "node-1", "localhost", 8081);

        assertEquals(CacheState.NODE_ADDED, payload.getCacheState());
        assertEquals("node-1", payload.getNodeId());
        assertEquals("localhost", payload.getHost());
        assertEquals(8081, payload.getPort());
    }

    @Test
    @DisplayName("Should create payload with NODE_REMOVED state")
    void shouldCreatePayloadWithNodeRemovedState() {

        MqttNodeEventPayload payload = new MqttNodeEventPayload(CacheState.NODE_REMOVED, "node-2", "192.168.1.1", 9090);

        assertEquals(CacheState.NODE_REMOVED, payload.getCacheState());
        assertEquals("node-2", payload.getNodeId());
        assertEquals("192.168.1.1", payload.getHost());
        assertEquals(9090, payload.getPort());
    }
}

