package com.epam.edgefabric.consistenthashing;

import com.epam.edgefabric.hashing.Hashing;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentNavigableMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.stream.Collectors;

public class ConsistentHashRingImpl<T extends Node> implements ConsistentHashRing<T> {

    private static final String NODE_VIRTUAL_KEY_SEPARATOR = "#";
    private final ConcurrentNavigableMap<Long,T> hashRing;
    private final Map<String, Set<Long>> nodeVirtualHashes;
    private final Hashing hashing;
    private final int virtualNodesPerNode;

    public ConsistentHashRingImpl(Hashing hashing,int virtualNodesPerNode){
        this.hashRing = new ConcurrentSkipListMap<>();
        this.nodeVirtualHashes = new ConcurrentHashMap<>();
        this.hashing = hashing;
        this.virtualNodesPerNode = virtualNodesPerNode;
    }

    @Override
    public synchronized void addNode(T node) {
        if(!nodeVirtualHashes.containsKey(node.getNodeId())){
            Set<Long> virtualHashes =  new HashSet<>();
            for(int i = 0;i<virtualNodesPerNode;i++){
                int hashValue = hashing.hash(node.getHashRingIdentifier() + NODE_VIRTUAL_KEY_SEPARATOR + i);
                long virtualHash = Integer.toUnsignedLong(hashValue);
                hashRing.put(virtualHash,node);
                virtualHashes.add(virtualHash);
            }
            nodeVirtualHashes.put(node.getNodeId(), virtualHashes);
        }
    }

    @Override
    public synchronized void removeNode(T node) {
        this.removeNode(node.getNodeId());
    }

    @Override
    public synchronized void removeNode(String nodeId) {
        Set<Long> removedNodesVirtual = nodeVirtualHashes.remove(nodeId);
        if(removedNodesVirtual != null){
            removedNodesVirtual.forEach(hashRing::remove);
        }
    }

    @Override
    public boolean isEmpty() {
        return hashRing.isEmpty();
    }

    @Override
    public int getNodeCount() {
        return nodeVirtualHashes.size();
    }

    @Override
    public T getNode(String key) {
        if(isEmpty()) return null;
        int keyHash = hashing.hash(key);
        long keyHashValue = Integer.toUnsignedLong(keyHash);
        Map.Entry<Long, T> ceilValue = hashRing.ceilingEntry(keyHashValue);
        if(ceilValue == null){
            ceilValue = hashRing.firstEntry();
        }
        return ceilValue.getValue();
    }

    @Override
    public List<T> getAllNodes() {
        return hashRing.values().stream()
                .distinct()
                .toList();
    }

    @Override
    public List<T> getNodes(String key, int count) {
        int keyHash = hashing.hash(key);
        long keyHashValue = Integer.toUnsignedLong(keyHash);

        List<T> selectedNodes = new ArrayList<>(count);
        Set<String> seenNodeIds = HashSet.newHashSet(count);
        int currentPhysicalNodes = Math.min(nodeVirtualHashes.size(), count);

        Iterator<T> viewIterator;

        viewIterator = hashRing.tailMap(keyHashValue).values().iterator();
        collectNodes(viewIterator, selectedNodes, currentPhysicalNodes, seenNodeIds);

        viewIterator = hashRing.headMap(keyHashValue).values().iterator();
        collectNodes(viewIterator, selectedNodes, currentPhysicalNodes, seenNodeIds);

        return Collections.unmodifiableList(selectedNodes);
    }


    private void collectNodes(Iterator<T> viewIterator, List<T> selectedNodes, int currentPhysicalNodes, Set<String> seenNodeIds) {

        while(viewIterator.hasNext()&&selectedNodes.size() < currentPhysicalNodes){
            T node = viewIterator.next();
            if(!seenNodeIds.contains(node.getNodeId())){
                selectedNodes.add(node);
                seenNodeIds.add(node.getNodeId());
            }
        }
    }

    @Override
    public Set<String> getAllNodeIds() {
        return nodeVirtualHashes.keySet().stream().collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public NavigableMap<Long, T> getRingSnapshot() {
        return Collections.unmodifiableNavigableMap(new TreeMap<>(hashRing));
    }

    @Override
    public int getVirtualNodesPerNode() {
        return virtualNodesPerNode;
    }
}
