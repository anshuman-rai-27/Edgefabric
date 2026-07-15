package com.epam.edgefabric.loadbalancer.strategy;

import com.epam.edgefabric.common.model.CacheNode;

import java.util.List;

public interface NodeSelectionStrategy {
    List<CacheNode> selectNodes(String key);
}