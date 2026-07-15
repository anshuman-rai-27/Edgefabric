package com.epam.edgefabric.cache_node_service.service.event;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;

import java.util.Map;
import java.util.Set;

/**
 * Decorator that gates all event publishing behind the runtime
 * {@link WebSocketToggleService} flag. When disabled, calls are
 * silently dropped (same cost as {@link NoOpCacheEventPublisher}).
 */
public class ToggleAwareCacheEventPublisher implements CacheEventPublisher {


    private final CacheEventPublisher delegate;
    private final WebSocketToggleService toggleService;

    public ToggleAwareCacheEventPublisher(CacheEventPublisher delegate,
                                          WebSocketToggleService toggleService) {
        this.delegate = delegate;
        this.toggleService = toggleService;
    }

    @Override
    public void publishChange(String key, CacheEntry entry) {
        if (toggleService.isEnabled()) {
            delegate.publishChange(key, entry);
        }
    }

    @Override
    public void publishRemovals(Set<String> removedKeys) {
        if (toggleService.isEnabled()) {
            delegate.publishRemovals(removedKeys);
        }
    }

    @Override
    public void publishStoreSnapshot(Map<String, CacheEntry> store) {
        if (toggleService.isEnabled()) {
            delegate.publishStoreSnapshot(store);
        }
    }
}

