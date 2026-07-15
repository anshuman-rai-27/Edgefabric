package com.epam.edgefabric.loadbalancer.rebalance.migration;

import com.epam.edgefabric.loadbalancer.rebalance.model.MigrationTask;
import com.epam.edgefabric.loadbalancer.rebalance.model.OwnershipDelta;

import java.util.List;

public interface MigrationPlanner {
    List<MigrationTask> createPlan(OwnershipDelta delta);
}

