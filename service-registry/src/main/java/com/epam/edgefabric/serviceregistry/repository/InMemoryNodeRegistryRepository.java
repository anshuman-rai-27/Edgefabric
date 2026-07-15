package com.epam.edgefabric.serviceregistry.repository;

import com.epam.edgefabric.serviceregistry.model.cachenodemodel.CacheNodeRecord;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Thread-safe, in-memory implementation of {@link NodeRegistryRepository}
 * backed by a {@link ConcurrentHashMap}.
 */
@Repository
public class InMemoryNodeRegistryRepository implements NodeRegistryRepository {

    private final ConcurrentMap<String, CacheNodeRecord> store = new ConcurrentHashMap<>();

    @Override
    public boolean containsKey(String nodeId) {
        return store.containsKey(nodeId);
    }

    @Override
    public void put(String nodeId, CacheNodeRecord cacheNodeRecord) {
        store.put(nodeId, cacheNodeRecord);
    }

    @Override
    public CacheNodeRecord putIfAbsent(String nodeId, CacheNodeRecord cacheNodeRecord) {
        return store.putIfAbsent(nodeId, cacheNodeRecord);
    }

    @Override
    public CacheNodeRecord get(String nodeId) {
        return store.get(nodeId);
    }

    @Override
    public CacheNodeRecord remove(String nodeId) {
        return store.remove(nodeId);
    }

    @Override
    public boolean remove(String nodeId, CacheNodeRecord expectedRecord) {
        return store.remove(nodeId, expectedRecord);
    }

    @Override
    public Collection<CacheNodeRecord> values() {
        return store.values();
    }
}
