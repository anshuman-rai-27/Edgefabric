package com.epam.edgefabric.serviceregistry.service.cachenodeservice;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.paho.client.mqttv3.IMqttClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.integration.mqtt.core.MqttPahoClientFactory;
import org.springframework.stereotype.Component;

/**
 * Manages the MQTT client lifecycle: connection on startup and
 * graceful disconnection on shutdown (SRP).
 * Uses {@link MqttPahoClientFactory} to create clients (Abstract Factory).
 */
@Component
@Slf4j
public class MqttConnectionManager {

    private final MqttPahoClientFactory clientFactory;

    @Value("${mqtt.client.id}")
    private String clientId;

    @Value("${mqtt.broker.url}")
    private String brokerUrl;

    private IMqttClient mqttClient;

    public MqttConnectionManager(MqttPahoClientFactory clientFactory) {
        this.clientFactory = clientFactory;
    }

    @PostConstruct
    public void connect() {
        try {
            mqttClient = clientFactory.getClientInstance(brokerUrl, clientId + "-publisher");
            mqttClient.connect(clientFactory.getConnectionOptions());
            log.info("MQTT client connected to broker '{}'", brokerUrl);
        } catch (Exception e) {
            log.error("Failed to connect to MQTT broker at '{}'", brokerUrl, e);
        }
    }

    @PreDestroy
    public void disconnect() {
        try {
            if (mqttClient != null && mqttClient.isConnected()) {
                mqttClient.disconnect();
                log.info("MQTT client disconnected");
            }
        } catch (Exception e) {
            log.error("Failed to disconnect MQTT client", e);
        }
    }

    /**
     * Returns the managed MQTT client instance.
     *
     * @return the {@link IMqttClient}, or {@code null} if connection failed
     */
    public IMqttClient getClient() {
        return mqttClient;
    }
}

