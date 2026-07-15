package com.epam.edgefabric.loadbalancer.rebalance.coordinator;

import com.epam.edgefabric.loadbalancer.rebalance.model.RebalanceContext;

public interface RebalanceStrategy {
    void execute(RebalanceContext context);
}

