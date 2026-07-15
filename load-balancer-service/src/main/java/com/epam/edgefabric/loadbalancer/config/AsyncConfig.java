package com.epam.edgefabric.loadbalancer.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

@Configuration
public class AsyncConfig {

    @Bean(name = "readRepairExecutor")
    public Executor readRepairExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(10);
        executor.setMaxPoolSize(30);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("read-repair-");
        executor.initialize();
        return executor;
    }

    /**
     * Dedicated thread pool for parallel cache node I/O (reads + writes).
     * Sized to handle 100 concurrent VUs × 3 replica calls each.
     */
    @Bean(name = "cacheNodeIOExecutor")
    public Executor cacheNodeIOExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(50);
        executor.setMaxPoolSize(200);
        executor.setQueueCapacity(500);
        executor.setThreadNamePrefix("cache-io-");
        executor.setKeepAliveSeconds(60);
        executor.initialize();
        return executor;
    }
}

