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

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Publishes this LB instance's rate-limit counters to the MQTT rate-limit-sync topic
 * at a configured interval. Also supports immediate broadcast when threshold is crossed.
 */
@Slf4j
@Component
public class RateLimitSyncPublisher {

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

    public RateLimitSyncPublisher(ObjectMapper objectMapper,
                                   MqttPahoClientFactory mqttClientFactory,
                                   RateLimitStore rateLimitStore,
                                   RateLimitProperties properties) {
        this.objectMapper = objectMapper;
        this.mqttClientFactory = mqttClientFactory;
        this.rateLimitStore = rateLimitStore;
        this.properties = properties;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void initialize() {
        connectToBroker();
    }

    private void connectToBroker() {
        try {
            String uniqueClientId = "ratelimit-pub-" + properties.getInstanceId() + "-"
                    + UUID.randomUUID().toString().substring(0, 8);
            mqttClient = mqttClientFactory.getClientInstance(brokerUrl, uniqueClientId);
            mqttClient.connect(mqttClientFactory.getConnectionOptions());
            connected.set(true);
            log.info("Rate-limit sync publisher connected to MQTT broker with clientId: {}", uniqueClientId);
        } catch (MqttException e) {
            connected.set(false);
            log.error("Failed to connect rate-limit sync publisher to MQTT broker: {}", e.getMessage());
        }
    }

    /**
     * Periodically broadcast this instance's rate-limit counters to peers.
     */
    @Scheduled(fixedDelayString = "${rate-limit.sync-interval-ms:500}")
    public void broadcastCounters() {
        if (!connected.get() || mqttClient == null || !mqttClient.isConnected()) {
            // Attempt reconnection
            connectToBroker();
            if (!connected.get()) {
                return;
            }
        }

        try {
            RateLimitSyncPayload payload = buildPayload();
            byte[] bytes = objectMapper.writeValueAsBytes(payload);
            MqttMessage message = new MqttMessage(bytes);
            message.setQos(0); // At-most-once for rate-limit sync (best-effort, low latency)
            message.setRetained(false);
            mqttClient.publish(rateLimitSyncTopic, message);
            log.trace("Published rate-limit sync: {} clients tracked", payload.getPerClient().size());
        } catch (Exception e) {
            log.warn("Failed to publish rate-limit sync: {}", e.getMessage());
            connected.set(false);
        }
    }

    /**
     * Immediate broadcast when a threshold is crossed (called by DistributedRateLimitService).
     */
    public void broadcastImmediate() {
        broadcastCounters();
    }

    private RateLimitSyncPayload buildPayload() {
        Map<String, RateLimitSyncPayload.ClientCounters> perClient = new HashMap<>();

        rateLimitStore.getReadCounters().forEach((clientId, counter) -> {
            SlidingWindowCounter writeCounter = rateLimitStore.getWriteCounter(clientId);
            perClient.put(clientId, RateLimitSyncPayload.ClientCounters.builder()
                    .readPrevCount(counter.getPreviousCount())
                    .readCurrCount(counter.getCurrentCount())
                    .writePrevCount(writeCounter.getPreviousCount())
                    .writeCurrCount(writeCounter.getCurrentCount())
                    .build());
        });

        // Also include clients that have only write counters
        rateLimitStore.getWriteCounters().forEach((clientId, counter) -> {
            if (!perClient.containsKey(clientId)) {
                SlidingWindowCounter readCounter = rateLimitStore.getReadCounter(clientId);
                perClient.put(clientId, RateLimitSyncPayload.ClientCounters.builder()
                        .readPrevCount(readCounter.getPreviousCount())
                        .readCurrCount(readCounter.getCurrentCount())
                        .writePrevCount(counter.getPreviousCount())
                        .writeCurrCount(counter.getCurrentCount())
                        .build());
            }
        });

        SlidingWindowCounter global = rateLimitStore.getGlobalCounter();

        return RateLimitSyncPayload.builder()
                .instanceId(properties.getInstanceId())
                .timestamp(System.currentTimeMillis())
                .perClientWindowStart(global.getWindowStart()) // approximate; per-client use 60s windows
                .globalWindowStart(global.getWindowStart())
                .perClient(perClient)
                .globalPrevCount(global.getPreviousCount())
                .globalCurrCount(global.getCurrentCount())
                .build();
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
                log.info("Rate-limit sync publisher disconnected from MQTT broker");
            }
        } catch (Exception e) {
            log.error("Error disconnecting rate-limit sync publisher", e);
        }
    }
}

