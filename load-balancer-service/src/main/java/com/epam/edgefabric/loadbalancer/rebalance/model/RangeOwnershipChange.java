package com.epam.edgefabric.loadbalancer.rebalance.model;

import com.epam.edgefabric.common.model.CacheNode;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

public record RangeOwnershipChange(
        long rangeStart,
        long rangeEnd,
        CacheNode gainingNode,
        CacheNode losingNode
) {

    public RangeOwnershipChange {
        Objects.requireNonNull(gainingNode, "Gaining node must not be null");
        Objects.requireNonNull(losingNode, "Losing node must not be null");
    }

    @Override
    public @NotNull String toString() {
        return "RangeOwnershipChange{range=[" + rangeStart + ", " + rangeEnd + "), " +
                "from=" + losingNode.getNodeId() + ", to=" + gainingNode.getNodeId() + "}";
    }
}

