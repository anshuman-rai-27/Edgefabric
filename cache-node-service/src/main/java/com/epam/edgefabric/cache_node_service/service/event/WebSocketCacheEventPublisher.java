package com.epam.edgefabric.cache_node_service.service.event;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.service.websocket.MessageTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * WebSocket-based publisher that sends cache events
 * to the /topic/cache destination.
 */
public class WebSocketCacheEventPublisher implements CacheEventPublisher {

    private static final Logger logger = LoggerFactory.getLogger(WebSocketCacheEventPublisher.class);
    private static final String CACHE_TOPIC = "/topic/cache";

    private final MessageTemplate messagingTemplate;

    public WebSocketCacheEventPublisher(MessageTemplate messagingTemplate) {
        this.messagingTemplate = Objects.requireNonNull(messagingTemplate, "MessageTemplate must not be null");
    }

    @Override
    public void publishChange(String key, CacheEntry entry) {
        Map<String, CacheEntry> delta = Map.of(key, entry);
        messagingTemplate.convertAndSend(CACHE_TOPIC, delta);
        logger.debug("Published delta change for key '{}' to {}", key, CACHE_TOPIC);
    }

    @Override
    public void publishRemovals(Set<String> removedKeys) {
        if (removedKeys == null || removedKeys.isEmpty()) return;
        messagingTemplate.convertAndSend(CACHE_TOPIC, Map.of("_removedKeys", removedKeys));
        logger.debug("Published removal of {} keys to {}", removedKeys.size(), CACHE_TOPIC);
    }

    @Override
    public void publishStoreSnapshot(Map<String, CacheEntry> store) {
        messagingTemplate.convertAndSend(CACHE_TOPIC, store);
        logger.debug("Published store snapshot to {} ({} entries)", CACHE_TOPIC, store.size());
    }
}

