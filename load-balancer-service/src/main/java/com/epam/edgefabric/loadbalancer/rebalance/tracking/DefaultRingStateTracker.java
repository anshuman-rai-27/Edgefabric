package com.epam.edgefabric.loadbalancer.rebalance.tracking;

import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.consistenthashing.ConsistentHashRing;
import com.epam.edgefabric.loadbalancer.rebalance.model.OwnershipDelta;
import com.epam.edgefabric.loadbalancer.rebalance.model.RangeOwnershipChange;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;

@Service
@Slf4j
public class DefaultRingStateTracker implements RingStateTracker {

    private final ConsistentHashRing<CacheNode> ring;
    private final int replicationFactor;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private NavigableMap<Long, CacheNode> beforeSnapshot;

    public DefaultRingStateTracker(
            ConsistentHashRing<CacheNode> ring,
            @Value("${consistent.hash.replication-factor:3}") int replicationFactor) {
        this.ring = ring;
        this.replicationFactor = replicationFactor;
    }

    @Override
    public void captureBeforeSnapshot() {
        lock.writeLock().lock();
        try {
            beforeSnapshot = ring.getRingSnapshot();
            log.debug("Captured before-snapshot with {} virtual nodes", beforeSnapshot.size());
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public OwnershipDelta computeDelta() {
        return computeDelta(Set.of());
    }

    @Override
    public OwnershipDelta computeDelta(Set<String> unavailableNodeIds) {
        lock.readLock().lock();
        try {
            if (beforeSnapshot == null || beforeSnapshot.isEmpty()) {
                log.info("No before-snapshot available — first node or initial state");
                return new OwnershipDelta(List.of());
            }
            NavigableMap<Long, CacheNode> afterSnapshot = ring.getRingSnapshot();
            if (afterSnapshot.isEmpty()) {
                log.warn("After-snapshot is empty — ring cleared?");
                return new OwnershipDelta(List.of());
            }
            return computeOwnershipDelta(beforeSnapshot, afterSnapshot, unavailableNodeIds);
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public void clearSnapshot() {
        lock.writeLock().lock();
        try {
            beforeSnapshot = null;
        } finally {
            lock.writeLock().unlock();
        }
    }

    private OwnershipDelta computeOwnershipDelta(
            NavigableMap<Long, CacheNode> oldRing,
            NavigableMap<Long, CacheNode> newRing,
            Set<String> unavailableNodeIds) {

        List<RangeOwnershipChange> changes = new ArrayList<>();
        List<Long> vnodePositions = new ArrayList<>(newRing.keySet());

        for (int i = 0; i < vnodePositions.size(); i++) {
            long currentPos = vnodePositions.get(i);
            long previousPos = (i == 0) ? vnodePositions.getLast() : vnodePositions.get(i - 1);

            List<CacheNode> newOwners = getOwnersFromSnapshot(newRing, currentPos, replicationFactor);
            List<CacheNode> oldOwners = getOwnersFromSnapshot(oldRing, currentPos, replicationFactor);

            Set<String> newOwnerIds = toNodeIdSet(newOwners);
            Set<String> oldOwnerIds = toNodeIdSet(oldOwners);

            for (CacheNode newOwner : newOwners) {
                if (!oldOwnerIds.contains(newOwner.getNodeId())) {
                    CacheNode source = findBestSource(oldOwners, newOwnerIds, unavailableNodeIds);
                    if (source != null) {
                        changes.add(new RangeOwnershipChange(previousPos, currentPos, newOwner, source));
                    }
                }
            }
        }

        log.info("Computed ownership delta: {} range changes from {} vnode positions",
                changes.size(), vnodePositions.size());
        return new OwnershipDelta(changes);
    }

    private List<CacheNode> getOwnersFromSnapshot(
            NavigableMap<Long, CacheNode> ringSnapshot, long hashPos, int count) {
        List<CacheNode> owners = new ArrayList<>(count);
        Set<String> seen = HashSet.newHashSet(count);
        NavigableMap<Long, CacheNode> tail = ringSnapshot.tailMap(hashPos, true);
        collectFromView(tail.values(), owners, seen, count);
        if (owners.size() < count) {
            collectFromView(ringSnapshot.values(), owners, seen, count);
        }
        return owners;
    }

    private void collectFromView(Collection<CacheNode> values, List<CacheNode> owners,
                                  Set<String> seen, int count) {
        for (CacheNode node : values) {
            if (owners.size() >= count) break;
            if (seen.add(node.getNodeId())) {
                owners.add(node);
            }
        }
    }

    private CacheNode findBestSource(List<CacheNode> oldOwners, Set<String> newOwnerIds,
                                      Set<String> unavailableNodeIds) {
        for (CacheNode node : oldOwners) {
            if (!newOwnerIds.contains(node.getNodeId())
                    && !unavailableNodeIds.contains(node.getNodeId())) {
                return node;
            }
        }
        for (CacheNode node : oldOwners) {
            if (!unavailableNodeIds.contains(node.getNodeId())) {
                return node;
            }
        }
        return null;
    }

    private Set<String> toNodeIdSet(List<CacheNode> nodes) {
        Set<String> ids = HashSet.newHashSet(nodes.size());
        for (CacheNode node : nodes) {
            ids.add(node.getNodeId());
        }
        return ids;
    }
}

