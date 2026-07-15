package com.epam.edgefabric.loadbalancer.rebalance.model;

import java.util.Set;
import java.util.function.Supplier;

public record RebalanceContext(
        Set<String> unavailableNodeIds,
        Supplier<Boolean> isCancelled
) {
    public RebalanceContext {
        unavailableNodeIds = unavailableNodeIds != null ? Set.copyOf(unavailableNodeIds) : Set.of();
    }
}

