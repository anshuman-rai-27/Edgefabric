package com.epam.edgefabric.serviceregistry.service.cachenodeservice;

import org.eclipse.paho.client.mqttv3.IMqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.integration.mqtt.core.MqttPahoClientFactory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MqttConnectionManagerTest {

    @Mock
    private MqttPahoClientFactory clientFactory;

    @Mock
    private IMqttClient mqttClient;

    @Mock
    private MqttConnectOptions connectOptions;

    private MqttConnectionManager connectionManager;

    @BeforeEach
    void setUp() throws Exception {
        when(clientFactory.getClientInstance(anyString(), anyString())).thenReturn(mqttClient);
        when(clientFactory.getConnectionOptions()).thenReturn(connectOptions);
        connectionManager = new MqttConnectionManager(clientFactory);
        setField(connectionManager, "clientId", "test-client");
        setField(connectionManager, "brokerUrl", "tcp://localhost:1883");
    }

    @Test
    @DisplayName("Should connect to MQTT broker on PostConstruct")
    void shouldConnectToBroker() throws Exception {
        connectionManager.connect();

        verify(clientFactory).getClientInstance("tcp://localhost:1883", "test-client-publisher");
        verify(mqttClient).connect(connectOptions);
    }

    @Test
    @DisplayName("Should handle connection failure gracefully")
    void shouldHandleConnectionFailure() throws Exception {
        doThrow(new MqttException(1)).when(mqttClient).connect(any());

        assertDoesNotThrow(() -> connectionManager.connect());
        verify(mqttClient).connect(connectOptions);
    }

    @Test
    @DisplayName("Should return MQTT client after connect")
    void shouldReturnClientAfterConnect() {
        connectionManager.connect();

        assertNotNull(connectionManager.getClient());
        assertSame(mqttClient, connectionManager.getClient());
    }

    @Test
    @DisplayName("Should disconnect when connected")
    void shouldDisconnectWhenConnected() throws Exception {
        connectionManager.connect();
        when(mqttClient.isConnected()).thenReturn(true);

        connectionManager.disconnect();

        verify(mqttClient).disconnect();
    }

    @Test
    @DisplayName("Should not disconnect when not connected")
    void shouldNotDisconnectWhenNotConnected() throws Exception {
        connectionManager.connect();
        when(mqttClient.isConnected()).thenReturn(false);

        connectionManager.disconnect();

        verify(mqttClient, never()).disconnect();
    }

    @Test
    @DisplayName("Should handle disconnect failure gracefully")
    void shouldHandleDisconnectFailure() throws Exception {
        connectionManager.connect();
        when(mqttClient.isConnected()).thenReturn(true);
        doThrow(new MqttException(1)).when(mqttClient).disconnect();

        assertDoesNotThrow(() -> connectionManager.disconnect());
    }

    private void setField(Object target, String fieldName, Object value) throws Exception {
        var field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }
}

