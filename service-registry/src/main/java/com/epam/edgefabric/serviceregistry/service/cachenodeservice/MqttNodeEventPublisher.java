package com.epam.edgefabric.serviceregistry.service.cachenodeservice;

import com.epam.edgefabric.serviceregistry.event.NodeEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.paho.client.mqttv3.IMqttClient;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * MQTT-based implementation of {@link NodeEventPublisher}.
 * Delegates connection management to {@link MqttConnectionManager} (SRP)
 * and focuses solely on serialising and publishing events.
 */
@Service
@Slf4j
public class MqttNodeEventPublisher implements NodeEventPublisher {

    private final MqttConnectionManager connectionManager;
    private final ObjectMapper objectMapper;

    @Value("${mqtt.topic.node-events}")
    private String topic;

    public MqttNodeEventPublisher(MqttConnectionManager connectionManager,
                                  ObjectMapper objectMapper) {
        this.connectionManager = connectionManager;
        this.objectMapper = objectMapper;
    }

    @Override
        public void publishNodeEvent(NodeEvent event) {
        IMqttClient client = connectionManager.getClient();
        if (client == null || !client.isConnected()) {
            log.error("MQTT client not connected — event dropped: {}", event);
            return;
        }
        try {
            String payload = objectMapper.writeValueAsString(event);
            MqttMessage message = new MqttMessage(payload.getBytes());
            message.setQos(1);
            client.publish(topic, message);
            log.info("MQTT message published to topic '{}'", topic);
        } catch (Exception e) {
            log.error("Failed to publish node event to MQTT topic '{}'", topic, e);
        }
    }
}

