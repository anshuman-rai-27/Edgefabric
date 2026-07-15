package com.epam.edgefabric.loadbalancer.rebalance.coordinator;

import com.epam.edgefabric.loadbalancer.rebalance.config.RebalanceProperties;
import com.epam.edgefabric.loadbalancer.rebalance.migration.MigrationExecutor;
import com.epam.edgefabric.loadbalancer.rebalance.migration.MigrationPlanner;
import com.epam.edgefabric.loadbalancer.rebalance.model.*;
import com.epam.edgefabric.loadbalancer.rebalance.throttle.MigrationThrottler;
import com.epam.edgefabric.loadbalancer.rebalance.tracking.ClusterStateService;
import com.epam.edgefabric.loadbalancer.rebalance.tracking.ProgressTracker;
import com.epam.edgefabric.loadbalancer.rebalance.tracking.RingStateTracker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;

@Service
@Slf4j
public class DefaultRebalanceStrategy implements RebalanceStrategy {

    private final RingStateTracker ringStateTracker;
    private final MigrationPlanner planner;
    private final MigrationExecutor executor;
    private final MigrationThrottler throttler;
    private final ProgressTracker progressTracker;
    private final ClusterStateService clusterStateService;
    private final RebalanceProperties properties;
    private final Executor migrationExecutor;

    public DefaultRebalanceStrategy(RingStateTracker ringStateTracker,
                                    MigrationPlanner planner,
                                    MigrationExecutor executor,
                                    MigrationThrottler throttler,
                                    ProgressTracker progressTracker,
                                    ClusterStateService clusterStateService,
                                    RebalanceProperties properties,
                                    @Qualifier("rebalanceExecutor") Executor migrationExecutor) {
        this.ringStateTracker = ringStateTracker;
        this.planner = planner;
        this.executor = executor;
        this.throttler = throttler;
        this.progressTracker = progressTracker;
        this.clusterStateService = clusterStateService;
        this.properties = properties;
        this.migrationExecutor = migrationExecutor;
    }

    @Override
    public void execute(RebalanceContext context) {
        log.info("••• Rebalance Phase 1: PLANNING •••");
        OwnershipDelta delta = ringStateTracker.computeDelta(context.unavailableNodeIds());
        if (delta.isEmpty()) {
            log.info("No ownership changes detected — skipping rebalance");
            return;
        }

        List<MigrationTask> plan = planner.createPlan(delta);
        progressTracker.initialize(plan);
        clusterStateService.setState(ClusterState.REBALANCING);
        log.info("Rebalance plan: {} migration tasks from {} ownership changes", plan.size(), delta.size());

        log.info("••• Rebalance Phase 2: MIGRATION (maxConcurrent={}) •••",
                properties.getMaxConcurrentStreams());
        executeMigrationPhase(plan, context);

        log.info("••• Rebalance Phase 3: CLEANUP •••");
        ringStateTracker.clearSnapshot();
        throttler.reset();
        clusterStateService.setState(ClusterState.NORMAL);

        RebalanceStatus status = progressTracker.buildStatus(
                clusterStateService.getState(), throttler.getCurrentDelayMs());
        log.info("••• Rebalance COMPLETED: {} tasks done, {} failed, {} keys transferred, {} bytes •••",
                status.completedTasks(), status.failedTasks(),
                status.keysTransferred(), status.bytesTransferred());
    }

    private void executeMigrationPhase(List<MigrationTask> plan, RebalanceContext context) {
        Semaphore concurrencyLimiter = new Semaphore(properties.getMaxConcurrentStreams());
        List<CompletableFuture<Void>> futures = new ArrayList<>(plan.size());

        for (MigrationTask task : plan) {
            if (Boolean.TRUE.equals(context.isCancelled().get())) {
                log.warn("Rebalance cancelled — skipping remaining {} tasks", plan.size() - futures.size());
                break;
            }
            if (progressTracker.shouldCircuitBreak()) {
                log.error("Circuit breaker tripped: >20% of tasks failed. Pausing migration.");
                clusterStateService.pause();
                try {
                    boolean resumed = clusterStateService.awaitResumeIfPaused(properties.getCircuitBreakerTimeoutMs());
                    if (!resumed) {
                        log.error("Circuit breaker pause timed out — auto-cancelling migration");
                        clusterStateService.setState(ClusterState.NORMAL);
                        return;
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    log.warn("Rebalance interrupted while waiting for resume");
                    clusterStateService.setState(ClusterState.NORMAL);
                    return;
                }
            }
            try { concurrencyLimiter.acquire(); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                clusterStateService.setState(ClusterState.NORMAL);
                return;
            }

            CompletableFuture<Void> future = CompletableFuture.runAsync(
                    () -> executeMigrationTask(task), migrationExecutor
            ).whenComplete((result, ex) -> concurrencyLimiter.release());
            futures.add(future);
        }

        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
    }

    private void executeMigrationTask(MigrationTask task) {
        progressTracker.markInProgress(task);
        int maxAttempts = properties.getRetryMaxTaskAttempts();

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                executor.execute(task, throttler);
                progressTracker.markCompleted(task);
                return;
            } catch (MigrationException e) {
                log.warn("Migration task failed (attempt {}/{}): {}", attempt, maxAttempts, task);
                if (attempt < maxAttempts) {
                    long backoff = properties.getRetryBaseBackoffMs() * (1L << (attempt - 1));
                    try { Thread.sleep(backoff); }
                    catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        progressTracker.markFailed(task);
                        return;
                    }
                }
            }
        }
        progressTracker.markFailed(task);
        log.error("Migration task permanently failed after {} attempts: {}", maxAttempts, task);
    }
}

