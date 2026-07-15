package com.epam.edgefabric.loadbalancer.rebalance.tracking;

import com.epam.edgefabric.loadbalancer.rebalance.model.OwnershipDelta;

import java.util.Set;

public interface RingStateTracker {
    void captureBeforeSnapshot();
    OwnershipDelta computeDelta();
    OwnershipDelta computeDelta(Set<String> unavailableNodeIds);
    void clearSnapshot();
}

