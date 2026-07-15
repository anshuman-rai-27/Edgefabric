package com.epam.edgefabric.loadbalancer.rebalance.tracking;

import com.epam.edgefabric.loadbalancer.rebalance.model.*;

import java.util.List;

public interface ProgressTracker {
    void initialize(List<MigrationTask> plan);
    void markInProgress(MigrationTask task);
    void markCompleted(MigrationTask task);
    void markFailed(MigrationTask task);
    void markSkipped(MigrationTask task);
    void recordBatchTransfer(int keyCount, long byteCount);
    MigrationStatus getTaskStatus(String taskId);
    RebalanceStatus buildStatus(ClusterState clusterState, long currentThrottleDelayMs);
    boolean shouldCircuitBreak();
    void reset();
}

