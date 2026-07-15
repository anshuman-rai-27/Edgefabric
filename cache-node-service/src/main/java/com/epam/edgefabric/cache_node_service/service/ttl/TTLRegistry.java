package com.epam.edgefabric.cache_node_service.service.ttl;

public interface TTLRegistry {
        void register(String key, long expiresAt);
        void unregister(String key,long expiresAt);
}
