package com.epam.edgefabric.loadbalancer.event;

import com.epam.edgefabric.common.event.MqttConnectionStateEvent;
import com.epam.edgefabric.common.event.MqttConnectionStateEvent.ConnectionStatus;
import com.epam.edgefabric.common.event.NodeAddedEvent;
import com.epam.edgefabric.common.event.NodeRemovedEvent;
import com.epam.edgefabric.common.model.CacheNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Application Event Tests")
class EventTests {

    private final CacheNode node = new CacheNode("node-1", "localhost", 8081);
    private final Object source = new Object();

    @Nested
    @DisplayName("NodeAddedEvent")
    class NodeAddedEventTests {

        @Test
        @DisplayName("Should store cache node and expose via getter")
        void shouldStoreCacheNode() {
            NodeAddedEvent event = new NodeAddedEvent(source, node);

            assertEquals(node, event.getCacheNode());
            assertSame(source, event.getSource());
        }

        @Test
        @DisplayName("toString should contain node details")
        void toStringShouldContainNodeDetails() {
            NodeAddedEvent event = new NodeAddedEvent(source, node);
            String result = event.toString();

            assertTrue(result.contains("node-1"));
            assertTrue(result.contains("localhost"));
            assertTrue(result.contains("8081"));
            assertTrue(result.contains("NodeAddedEvent"));
        }
    }

    @Nested
    @DisplayName("NodeRemovedEvent")
    class NodeRemovedEventTests {

        @Test
        @DisplayName("Should store cache node and expose via getter")
        void shouldStoreCacheNode() {
            NodeRemovedEvent event = new NodeRemovedEvent(source, node);

            assertEquals(node, event.getCacheNode());
            assertSame(source, event.getSource());
        }

        @Test
        @DisplayName("toString should contain node details")
        void toStringShouldContainNodeDetails() {
            NodeRemovedEvent event = new NodeRemovedEvent(source, node);
            String result = event.toString();

            assertTrue(result.contains("node-1"));
            assertTrue(result.contains("localhost"));
            assertTrue(result.contains("8081"));
            assertTrue(result.contains("NodeRemovedEvent"));
        }
    }

    @Nested
    @DisplayName("MqttConnectionStateEvent")
    class MqttConnectionStateEventTests {

        @Test
        @DisplayName("Should store status and message")
        void shouldStoreStatusAndMessage() {
            MqttConnectionStateEvent event = new MqttConnectionStateEvent(
                    source, ConnectionStatus.CONNECTED, "Broker connected");

            assertEquals(ConnectionStatus.CONNECTED, event.getStatus());
            assertEquals("Broker connected", event.getMessage());
            assertSame(source, event.getSource());
        }

        @Test
        @DisplayName("toString should contain status and message")
        void toStringShouldContainDetails() {
            MqttConnectionStateEvent event = new MqttConnectionStateEvent(
                    source, ConnectionStatus.DISCONNECTED, "Lost connection");
            String result = event.toString();

            assertTrue(result.contains("DISCONNECTED"));
            assertTrue(result.contains("Lost connection"));
            assertTrue(result.contains("MqttConnectionStateEvent"));
        }

        @Test
        @DisplayName("Should support all connection statuses")
        void shouldSupportAllStatuses() {
            for (ConnectionStatus status : ConnectionStatus.values()) {
                MqttConnectionStateEvent event = new MqttConnectionStateEvent(
                        source, status, "test");
                assertEquals(status, event.getStatus());
            }
        }
    }
}