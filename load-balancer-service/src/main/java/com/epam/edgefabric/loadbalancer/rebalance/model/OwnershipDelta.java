package com.epam.edgefabric.loadbalancer.rebalance.model;

import org.jetbrains.annotations.NotNull;

import java.util.List;

public record OwnershipDelta(List<RangeOwnershipChange> changes) {

    public OwnershipDelta {
        changes = changes != null ? List.copyOf(changes) : List.of();
    }

    public List<RangeOwnershipChange> getChanges() {
        return changes;
    }

    public boolean isEmpty() {
        return changes.isEmpty();
    }

    public int size() {
        return changes.size();
    }

    @Override
    public @NotNull String toString() {
        return "OwnershipDelta{changes=" + changes.size() + "}";
    }
}

