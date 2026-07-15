package com.epam.edgefabric.loadbalancer.rebalance.tracking;

import com.epam.edgefabric.loadbalancer.rebalance.metrics.RebalanceMetrics;
import com.epam.edgefabric.loadbalancer.rebalance.model.ClusterState;
import com.epam.edgefabric.loadbalancer.rebalance.model.MigrationPriority;
import com.epam.edgefabric.loadbalancer.rebalance.model.MigrationStatus;
import com.epam.edgefabric.loadbalancer.rebalance.model.MigrationTask;
import com.epam.edgefabric.loadbalancer.rebalance.model.RebalanceStatus;
import com.epam.edgefabric.common.model.CacheNode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("DefaultProgressTracker")
class DefaultProgressTrackerTest {

    private DefaultProgressTracker tracker;

    private CacheNode nodeA;
    private CacheNode nodeB;
    private MigrationTask task1;
    private MigrationTask task2;

    @BeforeEach
    void setUp() {
        tracker = new DefaultProgressTracker(new RebalanceMetrics(new SimpleMeterRegistry()));
        nodeA = new CacheNode("node-a", "host-a", 8081);
        nodeB = new CacheNode("node-b", "host-b", 8082);
        task1 = MigrationTask.of(nodeA, nodeB, 0L, 500_000_000L, MigrationPriority.NORMAL);
        task2 = MigrationTask.of(nodeA, nodeB, 500_000_000L, 1_000_000_000L, MigrationPriority.NORMAL);
    }

    // ─── initialize ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("initialize sets total tasks and resets all counters")
    void initialize_setsCounters() {
        tracker.initialize(List.of(task1, task2));

        RebalanceStatus status = tracker.buildStatus(ClusterState.NORMAL, 1L);
        assertThat(status.totalTasks()).isEqualTo(2);
        assertThat(status.completedTasks()).isZero();
        assertThat(status.failedTasks()).isZero();
        assertThat(status.pendingTasks()).isEqualTo(2);
    }

    @Test
    @DisplayName("initialize clears previous state")
    void initialize_clearsState() {
        tracker.initialize(List.of(task1));
        tracker.markCompleted(task1);

        tracker.initialize(List.of(task2)); // re-initialize with fresh plan
        RebalanceStatus status = tracker.buildStatus(ClusterState.NORMAL, 1L);
        assertThat(status.completedTasks()).isZero();
        assertThat(status.totalTasks()).isEqualTo(1);
    }

    // ─── markInProgress ───────────────────────────────────────────────────────

    @Test
    @DisplayName("markInProgress sets task status to IN_PROGRESS")
    void markInProgress_setsStatus() {
        tracker.initialize(List.of(task1));
        tracker.markInProgress(task1);

        assertThat(tracker.getTaskStatus(task1.id())).isEqualTo(MigrationStatus.IN_PROGRESS);
        RebalanceStatus status = tracker.buildStatus(ClusterState.REBALANCING, 1L);
        assertThat(status.inProgressTasks()).isEqualTo(1);
    }

    // ─── markCompleted ────────────────────────────────────────────────────────

    @Test
    @DisplayName("markCompleted increments completed and decrements inProgress")
    void markCompleted_updatesCounters() {
        tracker.initialize(List.of(task1));
        tracker.markInProgress(task1);
        tracker.markCompleted(task1);

        assertThat(tracker.getTaskStatus(task1.id())).isEqualTo(MigrationStatus.COMPLETED);
        RebalanceStatus status = tracker.buildStatus(ClusterState.NORMAL, 1L);
        assertThat(status.completedTasks()).isEqualTo(1);
        assertThat(status.inProgressTasks()).isZero();
        assertThat(status.progress()).isEqualTo(1.0);
    }

    // ─── markFailed ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("markFailed increments failedTasks and decrements inProgress")
    void markFailed_updatesCounters() {
        tracker.initialize(List.of(task1));
        tracker.markInProgress(task1);
        tracker.markFailed(task1);

        assertThat(tracker.getTaskStatus(task1.id())).isEqualTo(MigrationStatus.FAILED);
        RebalanceStatus status = tracker.buildStatus(ClusterState.NORMAL, 1L);
        assertThat(status.failedTasks()).isEqualTo(1);
        assertThat(status.inProgressTasks()).isZero();
    }

    // ─── markSkipped ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("markSkipped increments completed counter")
    void markSkipped_incrementsCompleted() {
        tracker.initialize(List.of(task1));
        tracker.markSkipped(task1);

        assertThat(tracker.getTaskStatus(task1.id())).isEqualTo(MigrationStatus.SKIPPED);
        RebalanceStatus status = tracker.buildStatus(ClusterState.NORMAL, 1L);
        assertThat(status.completedTasks()).isEqualTo(1);
    }

    // ─── recordBatchTransfer ─────────────────────────────────────────────────

    @Test
    @DisplayName("recordBatchTransfer accumulates keys and bytes transferred")
    void recordBatchTransfer_accumulates() {
        tracker.initialize(List.of(task1));
        tracker.recordBatchTransfer(50, 1024);
        tracker.recordBatchTransfer(30, 512);

        RebalanceStatus status = tracker.buildStatus(ClusterState.NORMAL, 1L);
        assertThat(status.keysTransferred()).isEqualTo(80L);
        assertThat(status.bytesTransferred()).isEqualTo(1536L);
    }

    // ─── getTaskStatus for unknown ID ────────────────────────────────────────

    @Test
    @DisplayName("getTaskStatus returns PENDING for unknown task ID")
    void getTaskStatus_unknownId_returnsPending() {
        assertThat(tracker.getTaskStatus("non-existent-id")).isEqualTo(MigrationStatus.PENDING);
    }

    // ─── shouldCircuitBreak ───────────────────────────────────────────────────

    @Test
    @DisplayName("shouldCircuitBreak returns false when no tasks")
    void shouldCircuitBreak_noTasks_false() {
        assertThat(tracker.shouldCircuitBreak()).isFalse();
    }

    @Test
    @DisplayName("shouldCircuitBreak returns false when failure rate <= 20%")
    void shouldCircuitBreak_lowFailureRate_false() {
        tracker.initialize(List.of(task1, task2));
        tracker.markInProgress(task1);
        tracker.markFailed(task1); // 1/2 = 50% > 20% → TRUE

        // Set up scenario with exactly 20%: 1 of 5 tasks (need 5 tasks)
        MigrationTask t3 = MigrationTask.of(nodeA, nodeB, 0L, 100L, MigrationPriority.NORMAL);
        MigrationTask t4 = MigrationTask.of(nodeA, nodeB, 100L, 200L, MigrationPriority.NORMAL);
        MigrationTask t5 = MigrationTask.of(nodeA, nodeB, 200L, 300L, MigrationPriority.NORMAL);
        tracker.initialize(List.of(task1, task2, t3, t4, t5));
        tracker.markInProgress(task1);
        tracker.markFailed(task1); // 1/5 = 20% — NOT > 20%

        assertThat(tracker.shouldCircuitBreak()).isFalse();
    }

    @Test
    @DisplayName("shouldCircuitBreak returns true when failure rate > 20%")
    void shouldCircuitBreak_highFailureRate_true() {
        tracker.initialize(List.of(task1, task2));
        tracker.markInProgress(task1);
        tracker.markFailed(task1); // 1/2 = 50% > threshold

        assertThat(tracker.shouldCircuitBreak()).isTrue();
    }

    // ─── buildStatus progress field ──────────────────────────────────────────

    @Test
    @DisplayName("buildStatus returns 0.0 progress when no tasks")
    void buildStatus_noTasks_zeroProgress() {
        RebalanceStatus status = tracker.buildStatus(ClusterState.NORMAL, 1L);
        assertThat(status.progress()).isZero();
        assertThat(status.startedAt()).isNull();
    }

    @Test
    @DisplayName("buildStatus progress is 0.5 when half tasks complete")
    void buildStatus_halfComplete_halfProgress() {
        tracker.initialize(List.of(task1, task2));
        tracker.markInProgress(task1);
        tracker.markCompleted(task1);

        RebalanceStatus status = tracker.buildStatus(ClusterState.REBALANCING, 5L);
        assertThat(status.progress()).isEqualTo(0.5);
        assertThat(status.pendingTasks()).isEqualTo(1);
        assertThat(status.currentThrottleDelayMs()).isEqualTo(5L);
    }

    // ─── reset ───────────────────────────────────────────────────────────────

    @Test
    @DisplayName("reset clears all state")
    void reset_clearsAllState() {
        tracker.initialize(List.of(task1));
        tracker.markInProgress(task1);
        tracker.markCompleted(task1);
        tracker.recordBatchTransfer(100, 2048);

        tracker.reset();

        RebalanceStatus status = tracker.buildStatus(ClusterState.NORMAL, 1L);
        assertThat(status.totalTasks()).isZero();
        assertThat(status.completedTasks()).isZero();
        assertThat(status.keysTransferred()).isZero();
        assertThat(status.startedAt()).isNull();
    }
}

