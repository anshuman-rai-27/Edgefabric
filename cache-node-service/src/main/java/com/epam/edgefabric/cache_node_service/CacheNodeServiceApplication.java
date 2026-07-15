package com.epam.edgefabric.cache_node_service;

import com.epam.edgefabric.cache_node_service.swim.config.SwimConfig;
import com.epam.edgefabric.cache_node_service.tracing.TracingProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableConfigurationProperties({SwimConfig.class, TracingProperties.class})
@EnableScheduling
@EnableAsync
public class CacheNodeServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(CacheNodeServiceApplication.class, args);
    }
}
