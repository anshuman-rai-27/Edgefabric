package com.epam.edgefabric.consistenthashing;

import java.util.List;
import java.util.NavigableMap;
import java.util.Set;

public interface ConsistentHashRing<T extends Node> {
    void addNode(T node);
    void removeNode(T node);
    void removeNode(String nodeId);
    boolean isEmpty();
    int getNodeCount();
    T getNode(String key);
    List<T> getAllNodes();
    List<T> getNodes(String key, int count);
    Set<String> getAllNodeIds();

    /**
     * Returns an immutable snapshot of the current hash ring for rebalancing delta computation.
     */
    NavigableMap<Long, T> getRingSnapshot();

    /**
     * Returns the number of virtual nodes configured per physical node.
     */
    int getVirtualNodesPerNode();
}
