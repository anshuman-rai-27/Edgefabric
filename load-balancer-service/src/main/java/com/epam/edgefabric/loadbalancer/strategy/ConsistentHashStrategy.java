package com.epam.edgefabric.loadbalancer.strategy;

import com.epam.edgefabric.consistenthashing.ConsistentHashRing;
import com.epam.edgefabric.common.model.CacheNode;

import java.util.List;

public class ConsistentHashStrategy implements NodeSelectionStrategy {

    private final ConsistentHashRing<CacheNode> consistentHashRing;
    private final int replicationFactor;

    public ConsistentHashStrategy(
            ConsistentHashRing<CacheNode> consistentHashRing,
            int replicationFactor) {
        this.consistentHashRing = consistentHashRing;
        this.replicationFactor = replicationFactor;
    }

    @Override
    public List<CacheNode> selectNodes(String key) {
        return consistentHashRing.getNodes(key, replicationFactor);
    }
}