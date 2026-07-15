package com.epam.edgefabric.cache_node_service.service.event;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Set;

/**
 * No-op implementation of CacheEventPublisher.
 * Used when WebSocket is disabled (cache.websocket.enabled=false)
 * to eliminate serialization and broker overhead from the hot path.
 */
public class NoOpCacheEventPublisher implements CacheEventPublisher {

    private static final Logger logger = LoggerFactory.getLogger(NoOpCacheEventPublisher.class);

    public NoOpCacheEventPublisher() {
        logger.info("WebSocket disabled — using NoOpCacheEventPublisher (zero-cost hot path)");
    }

    @Override
    public void publishChange(String key, CacheEntry entry) {
        // no-op
    }

    @Override
    public void publishRemovals(Set<String> removedKeys) {
        // no-op
    }

    @Override
    public void publishStoreSnapshot(Map<String, CacheEntry> store) {
        // no-op
    }
}

