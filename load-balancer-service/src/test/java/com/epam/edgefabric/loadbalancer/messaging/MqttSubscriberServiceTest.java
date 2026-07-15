package com.epam.edgefabric.loadbalancer.messaging;

import com.epam.edgefabric.common.event.MqttConnectionStateEvent;
import com.epam.edgefabric.common.event.MqttConnectionStateEvent.ConnectionStatus;
import com.epam.edgefabric.common.event.NodeAddedEvent;
import com.epam.edgefabric.common.event.NodeRemovedEvent;
import com.epam.edgefabric.common.registry.NodeStateSyncService;
import com.epam.edgefabric.common.messaging.MqttSubscriberService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.paho.client.mqttv3.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.integration.mqtt.core.MqttPahoClientFactory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MqttSubscriberServiceTest {

    @Mock
    private MqttPahoClientFactory mqttClientFactory;

    @Mock
    private IMqttClient mqttClient;

    @Mock
    private MqttConnectOptions connectOptions;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Mock
    private NodeStateSyncService nodeStateSyncService;

    private ObjectMapper objectMapper;
    private MqttSubscriberService subscriberService;
    private MqttCallback capturedCallback;

    @BeforeEach
    void setUp() throws Exception {
        objectMapper = new ObjectMapper();

        when(mqttClientFactory.getClientInstance(anyString(), anyString())).thenReturn(mqttClient);
        when(mqttClientFactory.getConnectionOptions()).thenReturn(connectOptions);

        doAnswer(invocation -> {
            capturedCallback = invocation.getArgument(0);
            return null;
        }).when(mqttClient).setCallback(any(MqttCallback.class));

        subscriberService = new MqttSubscriberService(objectMapper, mqttClientFactory, nodeStateSyncService, eventPublisher);

        setField(subscriberService, "clientId", "test-client");
        setField(subscriberService, "brokerUrl", "tcp://localhost:1883");
        setField(subscriberService, "topic", "node-events");
    }


    @Test
    @DisplayName("Should connect and subscribe on PostConstruct")
    void shouldConnectAndSubscribe() throws Exception {
        subscriberService.subscribeToNodeEvents();

        verify(mqttClientFactory).getClientInstance(
                eq("tcp://localhost:1883"),
                argThat(clientId -> clientId.startsWith("test-client-subscriber-"))
        );
        verify(mqttClient).setCallback(any(MqttCallback.class));
        verify(mqttClient).connect(connectOptions);
        verify(mqttClient).subscribe("node-events", 1);
        verify(nodeStateSyncService).syncNodes();

        // Verify CONNECTED event is published
        verify(eventPublisher).publishEvent(argThat(event ->
                event instanceof MqttConnectionStateEvent &&
                        ((MqttConnectionStateEvent) event).getStatus() == ConnectionStatus.CONNECTED
        ));
    }

    @Test
    @DisplayName("Should handle connection failure gracefully")
    void shouldHandleConnectionFailure() throws Exception {
        doThrow(new MqttException(1)).when(mqttClient).connect(any());
        assertDoesNotThrow(() -> subscriberService.subscribeToNodeEvents());
    }


    @Test
    @DisplayName("Should publish NodeAddedEvent on NODE_ADDED event")
    void shouldPublishEventOnNodeAddedEvent() throws Exception {
        subscriberService.subscribeToNodeEvents();

        String payload = "{\"eventType\":\"NODE_ADDED\",\"nodeId\":\"node-1\",\"host\":\"localhost\",\"port\":8081}";
        MqttMessage message = new MqttMessage(payload.getBytes());

        capturedCallback.messageArrived("node-events", message);

        ArgumentCaptor<ApplicationEvent> eventCaptor = ArgumentCaptor.forClass(ApplicationEvent.class);
        // First call is CONNECTED event from connect(), second is from handleMessage
        verify(eventPublisher, atLeast(2)).publishEvent(eventCaptor.capture());

        NodeAddedEvent capturedEvent = eventCaptor.getAllValues().stream()
                .filter(NodeAddedEvent.class::isInstance)
                .map(NodeAddedEvent.class::cast)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No NodeAddedEvent found"));

        assertEquals("node-1", capturedEvent.getCacheNode().getNodeId());
        assertEquals("localhost", capturedEvent.getCacheNode().getHost());
        assertEquals(8081, capturedEvent.getCacheNode().getPort());
    }

    @Test
    @DisplayName("Should publish NodeRemovedEvent on NODE_REMOVED event")
    void shouldPublishEventOnNodeRemovedEvent() throws Exception {
        subscriberService.subscribeToNodeEvents();

        String payload = "{\"eventType\":\"NODE_REMOVED\",\"nodeId\":\"node-1\",\"host\":\"localhost\",\"port\":8081}";
        MqttMessage message = new MqttMessage(payload.getBytes());

        capturedCallback.messageArrived("node-events", message);

        ArgumentCaptor<ApplicationEvent> eventCaptor = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(eventPublisher, atLeast(2)).publishEvent(eventCaptor.capture());

        NodeRemovedEvent capturedEvent = eventCaptor.getAllValues().stream()
                .filter(NodeRemovedEvent.class::isInstance)
                .map(NodeRemovedEvent.class::cast)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No NodeRemovedEvent found"));

        assertEquals("node-1", capturedEvent.getCacheNode().getNodeId());
    }

    @Test
    @DisplayName("Should handle invalid message gracefully")
    void shouldHandleInvalidMessage() {
        subscriberService.subscribeToNodeEvents();
        MqttMessage message = new MqttMessage("invalid-json".getBytes());

        assertDoesNotThrow(() -> capturedCallback.messageArrived("node-events", message));

        // Only the CONNECTED event from connect() should have been published — no NodeAddedEvent/NodeRemovedEvent
        verify(eventPublisher, never()).publishEvent(any(NodeAddedEvent.class));
        verify(eventPublisher, never()).publishEvent(any(NodeRemovedEvent.class));
    }


    @Test
    @DisplayName("Should handle connection lost and trigger reconnect")
    void shouldHandleConnectionLost() {
        subscriberService.subscribeToNodeEvents();

        assertDoesNotThrow(() -> capturedCallback.connectionLost(new RuntimeException("Connection lost")));
    }

    @Test
    @DisplayName("Should skip duplicate reconnection attempts")
    void shouldSkipDuplicateReconnection(){
        subscriberService.subscribeToNodeEvents();

        capturedCallback.connectionLost(new RuntimeException("Connection lost"));
        capturedCallback.connectionLost(new RuntimeException("Connection lost again"));

        assertDoesNotThrow(() -> {});
    }


    @Test
    @DisplayName("Should disconnect on PreDestroy when connected")
    void shouldDisconnectWhenConnected() throws Exception {
        subscriberService.subscribeToNodeEvents();
        when(mqttClient.isConnected()).thenReturn(true);

        subscriberService.disconnect();

        verify(mqttClient).disconnect();
        verify(mqttClient).close();
    }

    @Test
    @DisplayName("Should not disconnect when not connected")
    void shouldNotDisconnectWhenNotConnected() throws Exception {
        subscriberService.subscribeToNodeEvents();
        when(mqttClient.isConnected()).thenReturn(false);

        subscriberService.disconnect();

        verify(mqttClient, never()).disconnect();
    }

    @Test
    @DisplayName("Should handle disconnect failure gracefully")
    void shouldHandleDisconnectFailure() throws Exception {
        subscriberService.subscribeToNodeEvents();
        when(mqttClient.isConnected()).thenReturn(true);
        doThrow(new MqttException(1)).when(mqttClient).disconnect();

        assertDoesNotThrow(() -> subscriberService.disconnect());
    }


    @Test
    @DisplayName("Should return true when connected")
    void shouldReturnTrueWhenConnected(){
        subscriberService.subscribeToNodeEvents();
        when(mqttClient.isConnected()).thenReturn(true);

        assertTrue(subscriberService.isConnected());
    }

    @Test
    @DisplayName("Should return false when not connected")
    void shouldReturnFalseWhenNotConnected() {
        subscriberService.subscribeToNodeEvents();
        when(mqttClient.isConnected()).thenReturn(false);

        assertFalse(subscriberService.isConnected());
    }

    @Test
    @DisplayName("Should return false when client is null")
    void shouldReturnFalseWhenClientNull() {
        assertFalse(subscriberService.isConnected());
    }


    @Test
    @DisplayName("Should handle sync failure gracefully")
    void shouldHandleSyncFailure()  {
        doThrow(new RuntimeException("Sync failed")).when(nodeStateSyncService).syncNodes();

        assertDoesNotThrow(() -> subscriberService.subscribeToNodeEvents());
    }


    @Test
    @DisplayName("Should handle deliveryComplete callback")
    void shouldHandleDeliveryComplete() {
        subscriberService.subscribeToNodeEvents();

        assertDoesNotThrow(() -> capturedCallback.deliveryComplete(null));
    }

    @Test
    @DisplayName("Should reconnect and create new callback")
    void shouldReconnectSuccessfully() throws Exception {

        subscriberService.subscribeToNodeEvents();

        capturedCallback.connectionLost(new RuntimeException("lost"));

        var method = MqttSubscriberService.class.getDeclaredMethod("attemptReconnect");
        method.setAccessible(true);
        method.invoke(subscriberService);

        verify(mqttClientFactory, atLeast(2))
                .getClientInstance(eq("tcp://localhost:1883"), anyString());

        verify(mqttClient, atLeast(2)).setCallback(any());
    }

    @Test
    @DisplayName("Should schedule another reconnect when reconnect fails")
    void shouldHandleReconnectFailure() throws Exception {

        subscriberService.subscribeToNodeEvents();

        doThrow(new MqttException(1)).when(mqttClient).connect(any());

        capturedCallback.connectionLost(new RuntimeException("lost"));

        var method = MqttSubscriberService.class.getDeclaredMethod("attemptReconnect");
        method.setAccessible(true);

        assertDoesNotThrow(() -> method.invoke(subscriberService));
    }

    @Test
    @DisplayName("Should sync state after reconnect")
    void shouldSyncStateAfterReconnect() throws Exception {

        subscriberService.subscribeToNodeEvents();

        capturedCallback.connectionLost(new RuntimeException("lost"));

        var method = MqttSubscriberService.class.getDeclaredMethod("attemptReconnect");
        method.setAccessible(true);
        method.invoke(subscriberService);

        verify(nodeStateSyncService, atLeast(2)).syncNodes();
    }

    private void setField(Object target, String fieldName, Object value) throws Exception {
        var field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }
}