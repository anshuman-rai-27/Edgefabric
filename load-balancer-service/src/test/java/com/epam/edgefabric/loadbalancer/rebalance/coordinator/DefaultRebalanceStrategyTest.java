package com.epam.edgefabric.loadbalancer.rebalance.coordinator;

import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.loadbalancer.rebalance.config.RebalanceProperties;
import com.epam.edgefabric.loadbalancer.rebalance.migration.MigrationExecutor;
import com.epam.edgefabric.loadbalancer.rebalance.migration.MigrationPlanner;
import com.epam.edgefabric.loadbalancer.rebalance.model.*;
import com.epam.edgefabric.loadbalancer.rebalance.throttle.MigrationThrottler;
import com.epam.edgefabric.loadbalancer.rebalance.tracking.ClusterStateService;
import com.epam.edgefabric.loadbalancer.rebalance.tracking.ProgressTracker;
import com.epam.edgefabric.loadbalancer.rebalance.tracking.RingStateTracker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;

import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("DefaultRebalanceStrategy")
class DefaultRebalanceStrategyTest {

    @Mock RingStateTracker ringStateTracker;
    @Mock MigrationPlanner planner;
    @Mock MigrationExecutor migrationExecutor;
    @Mock MigrationThrottler throttler;
    @Mock ProgressTracker progressTracker;
    @Mock ClusterStateService clusterStateService;
    @Mock RebalanceProperties properties;

    private DefaultRebalanceStrategy strategy;

    /** Uses direct (synchronous) executor to keep tests deterministic */
    private final Executor syncExecutor = Runnable::run;

    private CacheNode nodeA;
    private CacheNode nodeB;
    private MigrationTask sampleTask;

    @BeforeEach
    void setUp() {
        strategy = new DefaultRebalanceStrategy(
                ringStateTracker, planner, migrationExecutor, throttler,
                progressTracker, clusterStateService, properties, syncExecutor);

        nodeA = new CacheNode("node-a", "cache-node-1", 8081);
        nodeB = new CacheNode("node-b", "cache-node-2", 8082);
        sampleTask = MigrationTask.of(nodeA, nodeB, 0L, 500_000_000L, MigrationPriority.NORMAL);

        when(properties.getMaxConcurrentStreams()).thenReturn(2);
        when(properties.getRetryMaxTaskAttempts()).thenReturn(3);
        when(properties.getRetryBaseBackoffMs()).thenReturn(1L);
        when(properties.getCircuitBreakerTimeoutMs()).thenReturn(100L);

        // buildStatus is called at the end of every execute() — return a valid stub
        RebalanceStatus stubStatus = new RebalanceStatus(
                ClusterState.NORMAL, 1, 1, 0, 0, 0, 1.0, 10L, 0L, 0L, Instant.now(), 1L);
        when(progressTracker.buildStatus(any(), anyLong())).thenReturn(stubStatus);
    }

    // ─── Empty delta ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("execute does nothing when ownership delta is empty")
    void execute_emptyDelta_skipsRebalance() {
        when(ringStateTracker.computeDelta(any())).thenReturn(new OwnershipDelta(List.of()));

        strategy.execute(new RebalanceContext(Set.of(), () -> false));

        verify(planner, never()).createPlan(any());
        verify(clusterStateService, never()).setState(any());
    }

    // ─── Happy path ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("execute completes successfully when all tasks succeed")
    void execute_allTasksSucceed_setsNormalState() throws Exception {
        OwnershipDelta delta = new OwnershipDelta(
                List.of(new RangeOwnershipChange(0L, 500_000_000L, nodeB, nodeA)));
        when(ringStateTracker.computeDelta(any())).thenReturn(delta);
        when(planner.createPlan(delta)).thenReturn(List.of(sampleTask));
        when(progressTracker.shouldCircuitBreak()).thenReturn(false);

        strategy.execute(new RebalanceContext(Set.of(), () -> false));

        verify(clusterStateService).setState(ClusterState.REBALANCING);
        verify(clusterStateService).setState(ClusterState.NORMAL);
        verify(migrationExecutor).execute(eq(sampleTask), any());
        verify(progressTracker).markCompleted(sampleTask);
    }

    // ─── Retry logic ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("execute retries task up to maxAttempts on MigrationException then marks failed")
    void execute_taskFailsAllRetries_marksAsFailed() throws Exception {
        OwnershipDelta delta = new OwnershipDelta(
                List.of(new RangeOwnershipChange(0L, 500_000_000L, nodeB, nodeA)));
        when(ringStateTracker.computeDelta(any())).thenReturn(delta);
        when(planner.createPlan(delta)).thenReturn(List.of(sampleTask));
        when(progressTracker.shouldCircuitBreak()).thenReturn(false);
        doThrow(new MigrationException("network error"))
                .when(migrationExecutor).execute(eq(sampleTask), any());

        strategy.execute(new RebalanceContext(Set.of(), () -> false));

        verify(migrationExecutor, times(3)).execute(eq(sampleTask), any());
        verify(progressTracker).markFailed(sampleTask);
    }

    @Test
    @DisplayName("execute succeeds on second attempt after first MigrationException")
    void execute_taskSucceedsOnRetry_marksCompleted() throws Exception {
        OwnershipDelta delta = new OwnershipDelta(
                List.of(new RangeOwnershipChange(0L, 500_000_000L, nodeB, nodeA)));
        when(ringStateTracker.computeDelta(any())).thenReturn(delta);
        when(planner.createPlan(delta)).thenReturn(List.of(sampleTask));
        when(progressTracker.shouldCircuitBreak()).thenReturn(false);
        doThrow(new MigrationException("transient"))
                .doNothing()
                .when(migrationExecutor).execute(eq(sampleTask), any());

        strategy.execute(new RebalanceContext(Set.of(), () -> false));

        verify(migrationExecutor, times(2)).execute(eq(sampleTask), any());
        verify(progressTracker).markCompleted(sampleTask);
    }

    // ─── Cancellation ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("execute skips tasks when cancellation flag is set before loop")
    void execute_cancelledBeforeLoop_skipsAllTasks() {
        MigrationTask task1 = MigrationTask.of(nodeA, nodeB, 0L, 100L, MigrationPriority.NORMAL);
        MigrationTask task2 = MigrationTask.of(nodeA, nodeB, 100L, 200L, MigrationPriority.NORMAL);
        OwnershipDelta delta = new OwnershipDelta(
                List.of(new RangeOwnershipChange(0L, 200L, nodeB, nodeA)));
        when(ringStateTracker.computeDelta(any())).thenReturn(delta);
        when(planner.createPlan(delta)).thenReturn(List.of(task1, task2));

        // isCancelled supplier returns true immediately
        Supplier<Boolean> cancelled = () -> true;
        strategy.execute(new RebalanceContext(Set.of(), cancelled));

        verifyNoInteractions(migrationExecutor);
    }

    // ─── Circuit breaker ──────────────────────────────────────────────────────

    @Test
    @DisplayName("execute pauses then auto-cancels when circuit breaker times out")
    void execute_circuitBreakerTimeout_stopsAndSetsNormal() throws Exception {
        OwnershipDelta delta = new OwnershipDelta(
                List.of(new RangeOwnershipChange(0L, 500_000_000L, nodeB, nodeA)));
        when(ringStateTracker.computeDelta(any())).thenReturn(delta);
        when(planner.createPlan(delta)).thenReturn(List.of(sampleTask));
        when(progressTracker.shouldCircuitBreak()).thenReturn(true);
        // awaitResumeIfPaused returns false → timeout → auto-cancel
        when(clusterStateService.awaitResumeIfPaused(anyLong())).thenReturn(false);

        strategy.execute(new RebalanceContext(Set.of(), () -> false));

        verify(clusterStateService).pause();
        verify(clusterStateService, atLeastOnce()).setState(ClusterState.NORMAL);
    }

    @Test
    @DisplayName("execute resumes and continues after circuit breaker pause resolves")
    void execute_circuitBreakerResumed_continuesExecution() throws Exception {
        OwnershipDelta delta = new OwnershipDelta(
                List.of(new RangeOwnershipChange(0L, 500_000_000L, nodeB, nodeA)));
        when(ringStateTracker.computeDelta(any())).thenReturn(delta);
        when(planner.createPlan(delta)).thenReturn(List.of(sampleTask));
        // First check: circuit breaks. Second check (after resume): no break.
        when(progressTracker.shouldCircuitBreak()).thenReturn(true).thenReturn(false);
        when(clusterStateService.awaitResumeIfPaused(anyLong())).thenReturn(true);
        when(progressTracker.shouldCircuitBreak()).thenReturn(false);

        strategy.execute(new RebalanceContext(Set.of(), () -> false));

        verify(clusterStateService).setState(ClusterState.NORMAL);
    }

    // ─── Cleanup phase ────────────────────────────────────────────────────────

    @Test
    @DisplayName("execute clears ring snapshot and resets throttler after completion")
    void execute_alwaysRunsCleanup() {
        OwnershipDelta delta = new OwnershipDelta(
                List.of(new RangeOwnershipChange(0L, 500_000_000L, nodeB, nodeA)));
        when(ringStateTracker.computeDelta(any())).thenReturn(delta);
        when(planner.createPlan(delta)).thenReturn(List.of(sampleTask));
        when(progressTracker.shouldCircuitBreak()).thenReturn(false);

        strategy.execute(new RebalanceContext(Set.of(), () -> false));

        verify(ringStateTracker).clearSnapshot();
        verify(throttler).reset();
    }

    @Test
    @DisplayName("execute initializes progress tracker with the created migration plan")
    void execute_initializesProgressTracker() {
        OwnershipDelta delta = new OwnershipDelta(
                List.of(new RangeOwnershipChange(0L, 500_000_000L, nodeB, nodeA)));
        when(ringStateTracker.computeDelta(any())).thenReturn(delta);
        when(planner.createPlan(delta)).thenReturn(List.of(sampleTask));
        when(progressTracker.shouldCircuitBreak()).thenReturn(false);

        strategy.execute(new RebalanceContext(Set.of(), () -> false));

        verify(progressTracker).initialize(List.of(sampleTask));
        verify(progressTracker).markInProgress(sampleTask);
    }
}

