package com.epam.edgefabric.loadbalancer.rebalance.tracking;

import com.epam.edgefabric.loadbalancer.rebalance.metrics.RebalanceMetrics;
import com.epam.edgefabric.loadbalancer.rebalance.model.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

@Service
@Slf4j
public class DefaultProgressTracker implements ProgressTracker {

    private final RebalanceMetrics metrics;

    public DefaultProgressTracker(RebalanceMetrics metrics) {
        this.metrics = metrics;
    }

    private final Map<String, MigrationStatus> taskStatuses = new ConcurrentHashMap<>();
    private final AtomicInteger totalTasks = new AtomicInteger(0);
    private final AtomicInteger completedTasks = new AtomicInteger(0);
    private final AtomicInteger failedTasks = new AtomicInteger(0);
    private final AtomicInteger inProgressTasks = new AtomicInteger(0);
    private final AtomicLong keysTransferred = new AtomicLong(0);
    private final AtomicLong bytesTransferred = new AtomicLong(0);
    private volatile Instant startedAt;

    @Override
    public void initialize(List<MigrationTask> plan) {
        taskStatuses.clear();
        totalTasks.set(plan.size());
        completedTasks.set(0);
        failedTasks.set(0);
        inProgressTasks.set(0);
        keysTransferred.set(0);
        bytesTransferred.set(0);
        startedAt = Instant.now();
        metrics.resetProgress();
        for (MigrationTask task : plan) {
            taskStatuses.put(task.id(), MigrationStatus.PENDING);
        }
        log.info("Progress tracker initialized for {} tasks", plan.size());
    }

    @Override public void markInProgress(MigrationTask task) {
        taskStatuses.put(task.id(), MigrationStatus.IN_PROGRESS);
        inProgressTasks.incrementAndGet();
    }
    @Override public void markCompleted(MigrationTask task) {
        taskStatuses.put(task.id(), MigrationStatus.COMPLETED);
        completedTasks.incrementAndGet();
        inProgressTasks.decrementAndGet();
        int total = totalTasks.get();
        if (total > 0) metrics.updateProgress(completedTasks.get() / (double) total);
    }
    @Override public void markFailed(MigrationTask task) {
        taskStatuses.put(task.id(), MigrationStatus.FAILED);
        failedTasks.incrementAndGet();
        inProgressTasks.decrementAndGet();
        int total = totalTasks.get();
        if (total > 0) metrics.updateProgress(completedTasks.get() / (double) total);
    }
    @Override public void markSkipped(MigrationTask task) {
        taskStatuses.put(task.id(), MigrationStatus.SKIPPED);
        completedTasks.incrementAndGet();
    }
    @Override public void recordBatchTransfer(int keyCount, long byteCount) {
        keysTransferred.addAndGet(keyCount);
        bytesTransferred.addAndGet(byteCount);
    }
    @Override public MigrationStatus getTaskStatus(String taskId) {
        return taskStatuses.getOrDefault(taskId, MigrationStatus.PENDING);
    }

    @Override
    public RebalanceStatus buildStatus(ClusterState clusterState, long currentThrottleDelayMs) {
        int total = totalTasks.get();
        int completed = completedTasks.get();
        int failed = failedTasks.get();
        int inProgress = inProgressTasks.get();
        int pending = total - completed - failed - inProgress;
        double progress = total > 0 ? completed / (double) total : 0.0;
        long estimatedSecondsRemaining = 0;
        if (startedAt != null && completed > 0) {
            long elapsedSeconds = Instant.now().getEpochSecond() - startedAt.getEpochSecond();
            double rate = (double) completed / elapsedSeconds;
            int remaining = total - completed - failed;
            estimatedSecondsRemaining = rate > 0 ? (long) (remaining / rate) : 0;
        }
        return new RebalanceStatus(clusterState, total, completed, failed, pending, inProgress,
                progress, keysTransferred.get(), bytesTransferred.get(),
                estimatedSecondsRemaining, startedAt, currentThrottleDelayMs);
    }

    @Override public boolean shouldCircuitBreak() {
        int total = totalTasks.get();
        int failed = failedTasks.get();
        return total > 0 && ((double) failed / total) > 0.20;
    }

    @Override public void reset() {
        taskStatuses.clear();
        totalTasks.set(0); completedTasks.set(0); failedTasks.set(0);
        inProgressTasks.set(0); keysTransferred.set(0); bytesTransferred.set(0);
        startedAt = null;
        metrics.resetProgress();
    }
}

