package com.epam.edgefabric.loadbalancer;

import com.epam.edgefabric.loadbalancer.ratelimit.RateLimitProperties;
import com.epam.edgefabric.loadbalancer.tracing.TracingProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(scanBasePackages = {
        "com.epam.edgefabric.loadbalancer",
        "com.epam.edgefabric.common"
})
@EnableScheduling
@EnableAsync
@EnableConfigurationProperties({TracingProperties.class, RateLimitProperties.class})
public class LoadBalancerServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(LoadBalancerServiceApplication.class, args);
    }
}