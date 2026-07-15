package com.epam.edgefabric.cache_node_service.config;

import com.epam.edgefabric.cache_node_service.service.eviction.EvictionStrategy;
import com.epam.edgefabric.cache_node_service.service.eviction.lru.LRUEvictionStrategy;
import com.epam.edgefabric.cache_node_service.service.store.CacheStore;
import com.epam.edgefabric.cache_node_service.service.ttl.TTLRegistry;
import com.epam.edgefabric.cache_node_service.util.TimeProvider;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class EvictionStrategyConfig {

    @Bean
    @ConditionalOnProperty(name = "cache.eviction.policy", havingValue = "LRU", matchIfMissing = true)
    public EvictionStrategy lruEvictionStrategy(CacheStore store,
                                                @Value("${lru.max.drain}") int maxDrain,
                                                @Value("${lru.eviction.ratio}") double ratio,
                                                TTLRegistry ttlRegistry,
                                                TimeProvider timeProvider,
                                                MeterRegistry meterRegistry,
                                                @Value("${node.id}") String nodeId) {
        return new LRUEvictionStrategy(store, maxDrain, ratio, ttlRegistry, timeProvider, meterRegistry, nodeId);
    }
}
