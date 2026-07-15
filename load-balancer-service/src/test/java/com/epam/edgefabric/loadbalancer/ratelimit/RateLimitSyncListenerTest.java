package com.epam.edgefabric.loadbalancer.ratelimit;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.integration.mqtt.core.MqttPahoClientFactory;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(MockitoExtension.class)
class RateLimitSyncListenerTest {

    @Mock
    private MqttPahoClientFactory mqttClientFactory;

    private ObjectMapper objectMapper;
    private RateLimitStore store;
    private RateLimitProperties properties;
    private RateLimitSyncListener listener;

    @BeforeEach
    void setUp() throws Exception {
        objectMapper = new ObjectMapper();
        store = new RateLimitStore();
        properties = new RateLimitProperties();
        properties.setInstanceId("lb-1");
        properties.setPeerStaleThresholdMs(10_000);

        listener = new RateLimitSyncListener(objectMapper, mqttClientFactory, store, properties);
        setField(listener, "brokerUrl", "tcp://localhost:1883");
        setField(listener, "rateLimitSyncTopic", "rate-limit-sync");
    }

    @Test
    @DisplayName("Should process peer message and update store")
    void shouldProcessPeerMessage() throws Exception {
        Map<String, RateLimitSyncPayload.ClientCounters> perClient = new HashMap<>();
        perClient.put("client-x", RateLimitSyncPayload.ClientCounters.builder()
                .readPrevCount(10).readCurrCount(20)
                .writePrevCount(5).writeCurrCount(8)
                .build());

        RateLimitSyncPayload payload = RateLimitSyncPayload.builder()
                .instanceId("lb-2")
                .timestamp(System.currentTimeMillis())
                .perClientWindowStart(System.currentTimeMillis() - 30_000)
                .globalWindowStart(System.currentTimeMillis() - 500)
                .perClient(perClient)
                .globalPrevCount(100)
                .globalCurrCount(50)
                .build();

        byte[] bytes = objectMapper.writeValueAsBytes(payload);
        MqttMessage msg = new MqttMessage(bytes);

        // Simulate message arrival via reflection on the private handleMessage method
        var method = RateLimitSyncListener.class.getDeclaredMethod("handleMessage", MqttMessage.class);
        method.setAccessible(true);
        method.invoke(listener, msg);

        // Verify peer state was stored
        assertThat(store.getPeerStates()).containsKey("lb-2");
        RateLimitStore.PeerState peerState = store.getPeerStates().get("lb-2");
        assertThat(peerState.getGlobalCurrCount()).isEqualTo(50);
        assertThat(peerState.getGlobalPrevCount()).isEqualTo(100);
        assertThat(peerState.getPerClient().get("client-x").getWriteCurrCount()).isEqualTo(8);
    }

    @Test
    @DisplayName("Should ignore own messages")
    void shouldIgnoreOwnMessages() throws Exception {
        RateLimitSyncPayload payload = RateLimitSyncPayload.builder()
                .instanceId("lb-1") // Same as this instance
                .timestamp(System.currentTimeMillis())
                .perClientWindowStart(System.currentTimeMillis())
                .globalWindowStart(System.currentTimeMillis())
                .perClient(Map.of())
                .globalPrevCount(0)
                .globalCurrCount(10)
                .build();

        byte[] bytes = objectMapper.writeValueAsBytes(payload);
        MqttMessage msg = new MqttMessage(bytes);

        var method = RateLimitSyncListener.class.getDeclaredMethod("handleMessage", MqttMessage.class);
        method.setAccessible(true);
        method.invoke(listener, msg);

        // Should not store own state
        assertThat(store.getPeerStates()).doesNotContainKey("lb-1");
    }

    @Test
    @DisplayName("Should cleanup stale peers")
    void shouldCleanupStalePeers() {
        RateLimitStore.PeerState staleState = new RateLimitStore.PeerState(
                System.currentTimeMillis() - 20_000, Map.of(), 0, 0, 0, 0);
        store.updatePeerState("lb-stale", staleState);

        RateLimitStore.PeerState freshState = new RateLimitStore.PeerState(
                System.currentTimeMillis(), Map.of(), 0, 0, 0, 0);
        store.updatePeerState("lb-fresh", freshState);

        listener.cleanupStalePeers();

        assertThat(store.getPeerStates()).doesNotContainKey("lb-stale");
        assertThat(store.getPeerStates()).containsKey("lb-fresh");
    }

    @Test
    @DisplayName("Should handle malformed messages gracefully")
    void shouldHandleMalformedMessages() throws Exception {
        MqttMessage msg = new MqttMessage("not-json".getBytes());

        var method = RateLimitSyncListener.class.getDeclaredMethod("handleMessage", MqttMessage.class);
        method.setAccessible(true);
        method.invoke(listener, msg);

        // Should not crash, peer states remain empty
        assertThat(store.getPeerStates()).isEmpty();
    }

    private void setField(Object target, String fieldName, Object value) throws Exception {
        var field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }
}

