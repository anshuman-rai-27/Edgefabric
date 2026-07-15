package com.epam.edgefabric.loadbalancer.rebalance.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

@Configuration
public class RebalanceConfig {

    private final RebalanceProperties properties;

    public RebalanceConfig(RebalanceProperties properties) {
        this.properties = properties;
    }

    @Bean(name = "rebalanceExecutor")
    public Executor rebalanceExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.getExecutorCorePoolSize());
        executor.setMaxPoolSize(properties.getExecutorMaxPoolSize());
        executor.setQueueCapacity(properties.getExecutorQueueCapacity());
        executor.setThreadNamePrefix("rebalance-");
        executor.setThreadPriority(Thread.NORM_PRIORITY - 2);
        executor.setKeepAliveSeconds(60);
        executor.initialize();
        return executor;
    }
}

