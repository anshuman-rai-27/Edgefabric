package com.epam.edgefabric.loadbalancer.ratelimit;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.paho.client.mqttv3.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.integration.mqtt.core.MqttPahoClientFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Subscribes to the MQTT rate-limit-sync topic and updates the RateLimitStore
 * with peer instance counters.
 */
@Slf4j
@Component
public class RateLimitSyncListener {

    private final ObjectMapper objectMapper;
    private final MqttPahoClientFactory mqttClientFactory;
    private final RateLimitStore rateLimitStore;
    private final RateLimitProperties properties;

    @Value("${mqtt.broker.url}")
    private String brokerUrl;

    @Value("${mqtt.topic.rate-limit-sync:rate-limit-sync}")
    private String rateLimitSyncTopic;

    private IMqttClient mqttClient;
    private final AtomicBoolean connected = new AtomicBoolean(false);

    public RateLimitSyncListener(ObjectMapper objectMapper,
                                  MqttPahoClientFactory mqttClientFactory,
                                  RateLimitStore rateLimitStore,
                                  RateLimitProperties properties) {
        this.objectMapper = objectMapper;
        this.mqttClientFactory = mqttClientFactory;
        this.rateLimitStore = rateLimitStore;
        this.properties = properties;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void subscribe() {
        connectAndSubscribe();
    }

    private void connectAndSubscribe() {
        try {
            String uniqueClientId = "ratelimit-sub-" + properties.getInstanceId() + "-"
                    + UUID.randomUUID().toString().substring(0, 8);
            mqttClient = mqttClientFactory.getClientInstance(brokerUrl, uniqueClientId);
            mqttClient.setCallback(createCallback());
            mqttClient.connect(mqttClientFactory.getConnectionOptions());
            mqttClient.subscribe(rateLimitSyncTopic, 0);
            connected.set(true);
            log.info("Rate-limit sync listener subscribed to topic: {} with clientId: {}",
                    rateLimitSyncTopic, uniqueClientId);
        } catch (MqttException e) {
            connected.set(false);
            log.error("Failed to subscribe to rate-limit sync topic: {}", e.getMessage());
        }
    }

    private MqttCallback createCallback() {
        return new MqttCallback() {
            @Override
            public void connectionLost(Throwable cause) {
                log.warn("Rate-limit sync listener lost connection: {}", cause.getMessage());
                connected.set(false);
            }

            @Override
            public void messageArrived(String topic, MqttMessage message) {
                handleMessage(message);
            }

            @Override
            public void deliveryComplete(IMqttDeliveryToken token) {
                // Not used for subscriber
            }
        };
    }

    private void handleMessage(MqttMessage message) {
        try {
            RateLimitSyncPayload payload = objectMapper.readValue(
                    message.getPayload(), RateLimitSyncPayload.class);

            // Ignore own messages
            if (properties.getInstanceId().equals(payload.getInstanceId())) {
                return;
            }

            RateLimitStore.PeerState peerState = new RateLimitStore.PeerState(
                    payload.getTimestamp(),
                    payload.getPerClient(),
                    payload.getGlobalPrevCount(),
                    payload.getGlobalCurrCount(),
                    payload.getGlobalWindowStart(),
                    payload.getPerClientWindowStart()
            );

            rateLimitStore.updatePeerState(payload.getInstanceId(), peerState);
            log.trace("Received rate-limit sync from peer: {}, clients: {}",
                    payload.getInstanceId(),
                    payload.getPerClient() != null ? payload.getPerClient().size() : 0);
        } catch (Exception e) {
            log.warn("Failed to parse rate-limit sync message: {}", e.getMessage());
        }
    }

    /**
     * Periodically remove stale peer states.
     */
    @Scheduled(fixedDelayString = "${rate-limit.peer-stale-threshold-ms:10000}")
    public void cleanupStalePeers() {
        rateLimitStore.removeStalePeers(properties.getPeerStaleThresholdMs());
    }

    public boolean isConnected() {
        return connected.get() && mqttClient != null && mqttClient.isConnected();
    }

    @PreDestroy
    public void disconnect() {
        try {
            if (mqttClient != null && mqttClient.isConnected()) {
                mqttClient.disconnect();
                mqttClient.close();
                log.info("Rate-limit sync listener disconnected from MQTT broker");
            }
        } catch (Exception e) {
            log.error("Error disconnecting rate-limit sync listener", e);
        }
    }
}

