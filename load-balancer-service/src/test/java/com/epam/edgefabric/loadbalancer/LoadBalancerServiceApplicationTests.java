package com.epam.edgefabric.loadbalancer;

import com.epam.edgefabric.common.messaging.MqttSubscriberService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(classes = LoadBalancerServiceApplication.class)
class LoadBalancerServiceApplicationTests {

    @MockitoBean
    private MqttSubscriberService mqttSubscriberService;

    @Test
    void contextLoads() {
        // @SpringBootTest already loads the full application context
    }
}