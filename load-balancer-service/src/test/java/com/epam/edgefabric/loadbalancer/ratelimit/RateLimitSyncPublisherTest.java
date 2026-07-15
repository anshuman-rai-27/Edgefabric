package com.epam.edgefabric.loadbalancer.ratelimit;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.paho.client.mqttv3.IMqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.integration.mqtt.core.MqttPahoClientFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RateLimitSyncPublisherTest {

    @Mock
    private MqttPahoClientFactory mqttClientFactory;
    @Mock
    private IMqttClient mqttClient;

    private ObjectMapper objectMapper;
    private RateLimitStore store;
    private RateLimitProperties properties;

    // Helper to create publisher via reflection since fields are @Value-injected
    private RateLimitSyncPublisher createPublisher() throws Exception {
        RateLimitSyncPublisher pub = new RateLimitSyncPublisher(
                objectMapper, mqttClientFactory, store, properties);
        // Set @Value fields via reflection
        setField(pub, "brokerUrl", "tcp://localhost:1883");
        setField(pub, "rateLimitSyncTopic", "rate-limit-sync");
        return pub;
    }

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        store = new RateLimitStore();
        properties = new RateLimitProperties();
        properties.setInstanceId("lb-test-1");
    }

    @Test
    @DisplayName("Should publish counter payload via MQTT")
    void shouldPublishCounterPayload() throws Exception {
        RateLimitSyncPublisher pub = createPublisher();

        when(mqttClientFactory.getClientInstance(any(), any())).thenReturn(mqttClient);
        when(mqttClientFactory.getConnectionOptions()).thenReturn(new MqttConnectOptions());
        when(mqttClient.isConnected()).thenReturn(true);

        // Initialize connection
        pub.initialize();

        // Add some traffic
        store.getWriteCounter("client-a").increment();
        store.getWriteCounter("client-a").increment();
        store.getReadCounter("client-a").increment();
        store.getGlobalCounter().increment();
        store.getGlobalCounter().increment();
        store.getGlobalCounter().increment();

        // Broadcast
        pub.broadcastCounters();

        ArgumentCaptor<MqttMessage> msgCaptor = ArgumentCaptor.forClass(MqttMessage.class);
        verify(mqttClient).publish(eq("rate-limit-sync"), msgCaptor.capture());

        MqttMessage sent = msgCaptor.getValue();
        RateLimitSyncPayload payload = objectMapper.readValue(sent.getPayload(), RateLimitSyncPayload.class);

        assertThat(payload.getInstanceId()).isEqualTo("lb-test-1");
        assertThat(payload.getPerClient()).containsKey("client-a");
        assertThat(payload.getPerClient().get("client-a").getWriteCurrCount()).isEqualTo(2);
        assertThat(payload.getPerClient().get("client-a").getReadCurrCount()).isEqualTo(1);
        assertThat(payload.getGlobalCurrCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("Should not publish when not connected")
    void shouldNotPublishWhenNotConnected() throws Exception {
        RateLimitSyncPublisher pub = createPublisher();

        when(mqttClientFactory.getClientInstance(any(), any())).thenThrow(new MqttException(0));

        pub.initialize();
        pub.broadcastCounters();

        verify(mqttClient, never()).publish(any(), any(MqttMessage.class));
    }

    @Test
    @DisplayName("Should report connection status")
    void shouldReportConnectionStatus() throws Exception {
        RateLimitSyncPublisher pub = createPublisher();

        when(mqttClientFactory.getClientInstance(any(), any())).thenReturn(mqttClient);
        when(mqttClientFactory.getConnectionOptions()).thenReturn(new MqttConnectOptions());
        when(mqttClient.isConnected()).thenReturn(true);

        pub.initialize();

        assertThat(pub.isConnected()).isTrue();
    }

    @Test
    @DisplayName("Should use QoS 0 for low-latency sync")
    void shouldUseQos0() throws Exception {
        RateLimitSyncPublisher pub = createPublisher();

        when(mqttClientFactory.getClientInstance(any(), any())).thenReturn(mqttClient);
        when(mqttClientFactory.getConnectionOptions()).thenReturn(new MqttConnectOptions());
        when(mqttClient.isConnected()).thenReturn(true);

        pub.initialize();
        pub.broadcastCounters();

        ArgumentCaptor<MqttMessage> msgCaptor = ArgumentCaptor.forClass(MqttMessage.class);
        verify(mqttClient).publish(any(), msgCaptor.capture());

        assertThat(msgCaptor.getValue().getQos()).isZero();
        assertThat(msgCaptor.getValue().isRetained()).isFalse();
    }

    private void setField(Object target, String fieldName, Object value) throws Exception {
        var field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }
}

