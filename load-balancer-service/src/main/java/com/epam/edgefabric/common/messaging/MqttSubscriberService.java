package com.epam.edgefabric.common.messaging;

import com.epam.edgefabric.common.event.CacheState;
import com.epam.edgefabric.common.event.MqttConnectionStateEvent;
import com.epam.edgefabric.common.event.MqttConnectionStateEvent.ConnectionStatus;
import com.epam.edgefabric.common.event.NodeAddedEvent;
import com.epam.edgefabric.common.event.NodeRemovedEvent;
import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.common.registry.NodeStateSyncService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.paho.client.mqttv3.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.integration.mqtt.core.MqttPahoClientFactory;
import org.springframework.stereotype.Service;

import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Subscribes to MQTT node-events topic and translates MQTT messages into
 * Spring application events (NodeAddedEvent / NodeRemovedEvent).
 * Handles reconnection with exponential backoff and state reconciliation.
 * Shared by load-balancer-service and rebalance-service.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MqttSubscriberService {

    private final ObjectMapper objectMapper;
    private final MqttPahoClientFactory mqttClientFactory;
    private final NodeStateSyncService nodeStateSyncService;
    private final ApplicationEventPublisher eventPublisher;

    @Value("${mqtt.client.id}")
    private String clientId;

    @Value("${mqtt.broker.url}")
    private String brokerUrl;

    @Value("${mqtt.topic.node-events}")
    private String topic;

    private IMqttClient mqttClient;
    private String uniqueClientId;

    private final AtomicBoolean isReconnecting = new AtomicBoolean(false);
    private final AtomicInteger reconnectAttempts = new AtomicInteger(0);

    private static final int MAX_RECONNECT_ATTEMPTS = 10;
    private static final int INITIAL_RECONNECT_DELAY_SECONDS = 1;
    private static final int MAX_RECONNECT_DELAY_SECONDS = 60;

    private final ScheduledExecutorService reconnectExecutor =
            Executors.newSingleThreadScheduledExecutor();

    @EventListener(ApplicationReadyEvent.class)
    public void subscribeToNodeEvents() {
        uniqueClientId = clientId + "-subscriber-"
                + UUID.randomUUID().toString().substring(0, 8);
        connect();
    }

    private void connect() {
        try {
            establishConnection();
            onConnectionEstablished("Connected to MQTT broker");
        } catch (MqttException e) {
            mqttClient = null;
            log.error("Failed to subscribe to MQTT topic", e);
            publishConnectionState(ConnectionStatus.DISCONNECTED,
                    "Failed to connect to MQTT broker: " + e.getMessage());
            scheduleReconnect();
        }
    }

    private void attemptReconnect() {
        log.info("Attempting to reconnect to MQTT broker (attempt {})",
                reconnectAttempts.get());
        try {
            cleanupExistingConnection();
            establishConnection();
            onConnectionEstablished("Reconnected to MQTT broker");
        } catch (MqttException e) {
            log.error("Reconnection attempt {} failed: {}",
                    reconnectAttempts.get(), e.getMessage());
            scheduleReconnect();
        }
    }

    private void establishConnection() throws MqttException {
        mqttClient = mqttClientFactory.getClientInstance(brokerUrl, uniqueClientId);
        mqttClient.setCallback(createCallback());
        mqttClient.connect(mqttClientFactory.getConnectionOptions());
        mqttClient.subscribe(topic, 1);

        reconnectAttempts.set(0);
        isReconnecting.set(false);
    }

    private void onConnectionEstablished(String context) {
        log.info("{} with clientId: {}", context, uniqueClientId);
        publishConnectionState(ConnectionStatus.CONNECTED,
                context + " with clientId: " + uniqueClientId);
        syncStateFromRegistry();
    }

    private MqttCallback createCallback() {
        return new MqttCallback() {
            @Override
            public void connectionLost(Throwable cause) {
                handleConnectionLost(cause);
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

    private void handleConnectionLost(Throwable cause) {
        log.warn("Connection to MQTT broker lost: {}", cause.getMessage());
        publishConnectionState(ConnectionStatus.DISCONNECTED,
                "Connection lost: " + cause.getMessage());

        if (!isReconnecting.compareAndSet(false, true)) {
            log.debug("Reconnection already in progress, skipping");
            return;
        }

        reconnectAttempts.set(0);
        scheduleReconnect();
    }

    private void scheduleReconnect() {
        int attempt = reconnectAttempts.incrementAndGet();

        if (attempt > MAX_RECONNECT_ATTEMPTS) {
            log.error("Max reconnection attempts ({}) exceeded.", MAX_RECONNECT_ATTEMPTS);
            isReconnecting.set(false);
            publishConnectionState(ConnectionStatus.DISCONNECTED,
                    "Max reconnection attempts exceeded (" + MAX_RECONNECT_ATTEMPTS + ")");
            syncStateFromRegistry();
            return;
        }

        int delaySeconds = Math.min(
                INITIAL_RECONNECT_DELAY_SECONDS * (int) Math.pow(2, attempt - 1.0),
                MAX_RECONNECT_DELAY_SECONDS);

        log.info("Scheduling reconnection attempt {} in {} seconds", attempt, delaySeconds);
        publishConnectionState(ConnectionStatus.RECONNECTING,
                "Reconnection attempt " + attempt + " scheduled in " + delaySeconds + "s");
        reconnectExecutor.schedule(this::attemptReconnect, delaySeconds, TimeUnit.SECONDS);
    }

    private void cleanupExistingConnection() {
        if (mqttClient == null) return;
        try {
            if (mqttClient.isConnected()) {
                mqttClient.disconnect();
            }
            mqttClient.close();
        } catch (Exception e) {
            log.debug("Error closing old MQTT client: {}", e.getMessage());
        }
    }

    private void syncStateFromRegistry() {
        try {
            log.info("Syncing node state from Service Registry...");
            nodeStateSyncService.syncNodes();
            log.info("Node state sync completed");
        } catch (Exception e) {
            log.error("Failed to sync state from Service Registry", e);
        }
    }

    private void handleMessage(MqttMessage message) {
        try {
            String payload = new String(message.getPayload());
            MqttNodeEventPayload event = objectMapper.readValue(payload, MqttNodeEventPayload.class);
            log.info("Received event: {}", event);

            CacheNode cacheNode = new CacheNode(event.getNodeId(), event.getHost(), event.getPort());

            if (event.getCacheState() == CacheState.NODE_ADDED) {
                eventPublisher.publishEvent(new NodeAddedEvent(this, cacheNode));
            } else if (event.getCacheState() == CacheState.NODE_REMOVED) {
                eventPublisher.publishEvent(new NodeRemovedEvent(this, cacheNode));
            }

            log.info("Published {} for node: {}", event.getCacheState(), event.getNodeId());
        } catch (Exception e) {
            log.error("Failed to process message", e);
        }
    }

    private void publishConnectionState(ConnectionStatus status, String message) {
        try {
            eventPublisher.publishEvent(new MqttConnectionStateEvent(this, status, message));
        } catch (Exception e) {
            log.warn("Failed to publish MqttConnectionStateEvent: {}", e.getMessage());
        }
    }

    public boolean isConnected() {
        return mqttClient != null && mqttClient.isConnected();
    }

    @PreDestroy
    public void disconnect() {
        reconnectExecutor.shutdownNow();
        try {
            if (mqttClient != null && mqttClient.isConnected()) {
                mqttClient.disconnect();
                mqttClient.close();
                log.info("Disconnected from MQTT broker");
            }
        } catch (Exception e) {
            log.error("Error disconnecting", e);
        }
    }
}

