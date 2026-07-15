package com.epam.edgefabric.loadbalancer.rebalance.migration;

import com.epam.edgefabric.loadbalancer.rebalance.model.MigrationException;
import com.epam.edgefabric.loadbalancer.rebalance.model.MigrationTask;
import com.epam.edgefabric.loadbalancer.rebalance.throttle.MigrationThrottler;

public interface MigrationExecutor {
    void execute(MigrationTask task, MigrationThrottler throttler) throws MigrationException;
}

