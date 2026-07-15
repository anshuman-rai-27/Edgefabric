package com.epam.edgefabric.serviceregistry.repository;

import com.epam.edgefabric.serviceregistry.model.cachenodemodel.CacheNodeRecord;

import java.util.Collection;

/**
 * Abstraction over the node registry store (DIP).
 * The service layer depends on this interface rather than on a concrete map.
 */
public interface NodeRegistryRepository {

    boolean containsKey(String nodeId);

    void put(String nodeId, CacheNodeRecord cacheNodeRecord);

    CacheNodeRecord putIfAbsent(String nodeId, CacheNodeRecord cacheNodeRecord);

    CacheNodeRecord get(String nodeId);

    CacheNodeRecord remove(String nodeId);

    boolean remove(String nodeId, CacheNodeRecord expectedRecord);

    Collection<CacheNodeRecord> values();
}
