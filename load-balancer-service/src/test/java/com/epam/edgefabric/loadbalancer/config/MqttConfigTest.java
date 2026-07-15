package com.epam.edgefabric.loadbalancer.config;

import com.epam.edgefabric.common.config.MqttConfig;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.integration.mqtt.core.MqttPahoClientFactory;

import static org.junit.jupiter.api.Assertions.*;

class MqttConfigTest {

    private MqttConfig mqttConfig;

    @BeforeEach
    void setUp() throws Exception {
        mqttConfig = new MqttConfig();
        setField(mqttConfig, "brokerUrl", "tcp://localhost:1883");
    }

    @Test
    @DisplayName("Should create MqttPahoClientFactory bean")
    void shouldCreateMqttClientFactory() {
        MqttPahoClientFactory factory = mqttConfig.mqttPahoClientFactory();
        assertNotNull(factory);
    }

    @Test
    @DisplayName("Should configure connection options correctly")
    void shouldConfigureConnectionOptions() {

        MqttPahoClientFactory factory = mqttConfig.mqttPahoClientFactory();
        MqttConnectOptions options = factory.getConnectionOptions();

        assertNotNull(options);
        assertTrue(options.isCleanSession());
        assertTrue(options.isAutomaticReconnect());
        assertEquals(10, options.getConnectionTimeout());
        assertEquals(30, options.getKeepAliveInterval());
        assertArrayEquals(new String[]{"tcp://localhost:1883"}, options.getServerURIs());
    }

    private void setField(Object target, String fieldName, Object value) throws Exception {
        var field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }
}