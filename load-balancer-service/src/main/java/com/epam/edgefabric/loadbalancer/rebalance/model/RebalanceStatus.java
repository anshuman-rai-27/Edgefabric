package com.epam.edgefabric.loadbalancer.rebalance.model;

import java.time.Instant;

public record RebalanceStatus(
        ClusterState clusterState,
        int totalTasks,
        int completedTasks,
        int failedTasks,
        int pendingTasks,
        int inProgressTasks,
        double progress,
        long keysTransferred,
        long bytesTransferred,
        long estimatedSecondsRemaining,
        Instant startedAt,
        long currentThrottleDelayMs
) {}

