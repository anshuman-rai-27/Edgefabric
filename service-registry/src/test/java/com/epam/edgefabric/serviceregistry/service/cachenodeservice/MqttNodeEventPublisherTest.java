package com.epam.edgefabric.serviceregistry.service.cachenodeservice;

import com.epam.edgefabric.serviceregistry.event.EventType;
import com.epam.edgefabric.serviceregistry.event.NodeEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.paho.client.mqttv3.IMqttClient;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MqttNodeEventPublisherTest {

    @Mock
    private MqttConnectionManager connectionManager;

    @Mock
    private IMqttClient mqttClient;

    private ObjectMapper objectMapper;
    private MqttNodeEventPublisher publisher;

    @BeforeEach
    void setUp() throws Exception {
        objectMapper = new ObjectMapper();
        publisher = new MqttNodeEventPublisher(connectionManager, objectMapper);
        setField(publisher, "topic", "node-events");
    }

    @Test
    @DisplayName("Should publish node event successfully")
    void shouldPublishNodeEvent() throws Exception {
        when(connectionManager.getClient()).thenReturn(mqttClient);
        when(mqttClient.isConnected()).thenReturn(true);

        NodeEvent event = NodeEvent.builder()
                .eventType(EventType.NODE_ADDED)
                .nodeId("node-1")
                .host("localhost")
                .port(8081)
                .build();

        publisher.publishNodeEvent(event);

        ArgumentCaptor<MqttMessage> messageCaptor = ArgumentCaptor.forClass(MqttMessage.class);
        verify(mqttClient).publish(eq("node-events"), messageCaptor.capture());

        MqttMessage capturedMessage = messageCaptor.getValue();
        assertEquals(1, capturedMessage.getQos());

        String payload = new String(capturedMessage.getPayload());
        assertTrue(payload.contains("NODE_ADDED"));
        assertTrue(payload.contains("node-1"));
        assertTrue(payload.contains("localhost"));
        assertTrue(payload.contains("8081"));
    }

    @Test
    @DisplayName("Should drop event when client is null")
    void shouldDropEventWhenClientNull() throws Exception {
        when(connectionManager.getClient()).thenReturn(null);

        NodeEvent event = NodeEvent.builder()
                .eventType(EventType.NODE_ADDED)
                .nodeId("node-1")
                .host("localhost")
                .port(8081)
                .build();

        publisher.publishNodeEvent(event);

        verify(mqttClient, never()).publish(anyString(), any(MqttMessage.class));
    }

    @Test
    @DisplayName("Should drop event when client not connected")
    void shouldDropEventWhenNotConnected() throws Exception {
        when(connectionManager.getClient()).thenReturn(mqttClient);
        when(mqttClient.isConnected()).thenReturn(false);

        NodeEvent event = NodeEvent.builder()
                .eventType(EventType.NODE_ADDED)
                .nodeId("node-1")
                .host("localhost")
                .port(8081)
                .build();

        publisher.publishNodeEvent(event);

        verify(mqttClient, never()).publish(anyString(), any(MqttMessage.class));
    }

    @Test
    @DisplayName("Should handle publish failure gracefully")
    void shouldHandlePublishFailure() throws Exception {
        when(connectionManager.getClient()).thenReturn(mqttClient);
        when(mqttClient.isConnected()).thenReturn(true);
        doThrow(new MqttException(1)).when(mqttClient).publish(anyString(), any(MqttMessage.class));

        NodeEvent event = NodeEvent.builder()
                .eventType(EventType.NODE_ADDED)
                .nodeId("node-1")
                .host("localhost")
                .port(8081)
                .build();

        assertDoesNotThrow(() -> publisher.publishNodeEvent(event));
    }

    private void setField(Object target, String fieldName, Object value) throws Exception {
        var field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }
}

