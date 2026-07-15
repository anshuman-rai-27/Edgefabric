package com.epam.edgefabric.cache_node_service.config;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.service.event.CacheEventPublisher;
import com.epam.edgefabric.cache_node_service.service.event.NoOpCacheEventPublisher;
import com.epam.edgefabric.cache_node_service.service.event.ToggleAwareCacheEventPublisher;
import com.epam.edgefabric.cache_node_service.service.event.WebSocketCacheEventPublisher;
import com.epam.edgefabric.cache_node_service.service.event.WebSocketToggleService;
import com.epam.edgefabric.cache_node_service.service.read.CacheReadPolicy;
import com.epam.edgefabric.cache_node_service.service.read.LazyExpiringReadPolicy;
import com.epam.edgefabric.cache_node_service.service.store.CacheStore;
import com.epam.edgefabric.cache_node_service.service.store.ConcurrentMapCacheStore;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import com.epam.edgefabric.cache_node_service.service.websocket.MessageTemplate;
import com.epam.edgefabric.cache_node_service.service.write.CacheWritePolicy;
import com.epam.edgefabric.cache_node_service.service.write.DefaultCacheWritePolicy;
import com.epam.edgefabric.cache_node_service.util.TimeProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Configuration
public class StoreConfig {
    @Bean
    public ConcurrentMap<String, CacheEntry> keyValueStore() {
        return new ConcurrentHashMap<>();
    }

    @Bean
    public CacheStore cacheStore(ConcurrentMap<String, CacheEntry> keyValueStore,
                                 MeterRegistry meterRegistry,
                                 @Value("${node.id}") String nodeId) {
        return new ConcurrentMapCacheStore(keyValueStore, meterRegistry, nodeId);
    }

    @Bean
    public ConcurrentMap<Long, Set<String>> buckets() {
        return new ConcurrentHashMap<>();
    }

    @Bean
    public CacheWritePolicy cacheWritePolicy() {
        return new DefaultCacheWritePolicy();
    }

    @Bean
    public CacheReadPolicy cacheReadPolicy() {
        return new LazyExpiringReadPolicy();
    }

    @Bean
    public TimeProvider timeProvider() {
        return System::currentTimeMillis;
    }

    @Bean
    @ConditionalOnProperty(name = "cache.websocket.enabled", havingValue = "true", matchIfMissing = true)
    public CacheEventPublisher webSocketCacheEventPublisher(MessageTemplate messagingTemplate,
                                                             WebSocketToggleService toggleService) {
        return new ToggleAwareCacheEventPublisher(
                new WebSocketCacheEventPublisher(messagingTemplate), toggleService);
    }

    @Bean
    @ConditionalOnProperty(name = "cache.websocket.enabled", havingValue = "false")
    public CacheEventPublisher noOpCacheEventPublisher(WebSocketToggleService toggleService) {
        return new ToggleAwareCacheEventPublisher(
                new NoOpCacheEventPublisher(), toggleService);
    }
}
