package com.epam.edgefabric.loadbalancer.rebalance.model;

import lombok.Getter;

@Getter
public enum MigrationPriority {
    URGENT(0),
    HIGH(1),
    NORMAL(2),
    LOW(3);

    private final int order;

    MigrationPriority(int order) {
        this.order = order;
    }
}

