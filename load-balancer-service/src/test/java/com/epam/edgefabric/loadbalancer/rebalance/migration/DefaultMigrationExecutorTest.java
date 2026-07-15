package com.epam.edgefabric.loadbalancer.rebalance.migration;

import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.loadbalancer.rebalance.config.RebalanceProperties;
import com.epam.edgefabric.loadbalancer.rebalance.metrics.RebalanceMetrics;
import com.epam.edgefabric.loadbalancer.rebalance.model.MigrationException;
import com.epam.edgefabric.loadbalancer.rebalance.model.MigrationPriority;
import com.epam.edgefabric.loadbalancer.rebalance.model.MigrationTask;
import com.epam.edgefabric.loadbalancer.rebalance.model.PushStatusResult;
import com.epam.edgefabric.loadbalancer.rebalance.service.RebalanceCacheNodeClient;
import com.epam.edgefabric.loadbalancer.rebalance.throttle.MigrationThrottler;
import com.epam.edgefabric.loadbalancer.rebalance.tracking.ProgressTracker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("DefaultMigrationExecutor")
class DefaultMigrationExecutorTest {

    @Mock RebalanceCacheNodeClient cacheNodeClient;
    @Mock RebalanceProperties properties;
    @Mock ProgressTracker progressTracker;
    @Mock RebalanceMetrics metrics;
    @Mock MigrationThrottler throttler;

    private DefaultMigrationExecutor executor;
    private MigrationTask task;

    @BeforeEach
    void setUp() {
        executor = new DefaultMigrationExecutor(cacheNodeClient, properties, progressTracker, metrics);

        CacheNode source = new CacheNode("node-1", "cache-node-1", 8081);
        CacheNode target = new CacheNode("node-2", "cache-node-2", 8082);
        task = MigrationTask.of(source, target, 0L, 1_000_000_000L, MigrationPriority.NORMAL);

        when(properties.getPushRangeMaxPollAttempts()).thenReturn(5);
        when(properties.getPushRangePollIntervalMs()).thenReturn(10L);
    }

    @Test
    @DisplayName("execute succeeds when push-range returns COMPLETED on first poll")
    void execute_completedOnFirstPoll() {
        when(cacheNodeClient.pushRange(any(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn("task-abc");
        when(cacheNodeClient.getPushStatus(any(), eq("task-abc")))
                .thenReturn(new PushStatusResult("task-abc", "COMPLETED", 42, null));

        assertDoesNotThrow(() -> executor.execute(task, throttler));

        verify(progressTracker).recordBatchTransfer(42, 0);
        verify(metrics).recordKeysMigrated(42);
    }

    @Test
    @DisplayName("execute succeeds when IN_PROGRESS then COMPLETED after second poll")
    void execute_inProgressThenCompleted() throws Exception {
        when(cacheNodeClient.pushRange(any(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn("task-xyz");
        when(cacheNodeClient.getPushStatus(any(), eq("task-xyz")))
                .thenReturn(new PushStatusResult("task-xyz", "IN_PROGRESS", 5, null))
                .thenReturn(new PushStatusResult("task-xyz", "COMPLETED", 20, null));

        assertDoesNotThrow(() -> executor.execute(task, throttler));

        verify(progressTracker).recordBatchTransfer(20, 0);
        verify(metrics).recordKeysMigrated(20);
        verify(throttler, atLeastOnce()).waitIfNeeded();
    }

    @Test
    @DisplayName("execute throws MigrationException when push-range initiation fails")
    void execute_initiationThrows_wrapsMigrationException() {
        when(cacheNodeClient.pushRange(any(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenThrow(new RuntimeException("connection refused"));

        assertThatThrownBy(() -> executor.execute(task, throttler))
                .isInstanceOf(MigrationException.class)
                .hasMessageContaining("Failed to initiate push-range");
    }

    @Test
    @DisplayName("execute throws MigrationException when source reports FAILED")
    void execute_sourceFailed_throwsMigrationException() {
        when(cacheNodeClient.pushRange(any(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn("task-fail");
        when(cacheNodeClient.getPushStatus(any(), eq("task-fail")))
                .thenReturn(new PushStatusResult("task-fail", "FAILED", 0, "disk full"));

        assertThatThrownBy(() -> executor.execute(task, throttler))
                .isInstanceOf(MigrationException.class)
                .hasMessageContaining("Push-range failed on source node");
    }

    @Test
    @DisplayName("execute throws MigrationException when max poll attempts exhausted")
    void execute_pollTimeout_throwsMigrationException() {
        when(cacheNodeClient.pushRange(any(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn("task-timeout");
        when(cacheNodeClient.getPushStatus(any(), eq("task-timeout")))
                .thenReturn(new PushStatusResult("task-timeout", "IN_PROGRESS", 0, null));

        assertThatThrownBy(() -> executor.execute(task, throttler))
                .isInstanceOf(MigrationException.class)
                .hasMessageContaining("timed out");
    }

    @Test
    @DisplayName("execute logs transient polling errors and retries")
    void execute_transientPollingError_retriesUntilCompleted() {
        when(cacheNodeClient.pushRange(any(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn("task-transient");
        when(cacheNodeClient.getPushStatus(any(), eq("task-transient")))
                .thenThrow(new RuntimeException("timeout"))
                .thenReturn(new PushStatusResult("task-transient", "COMPLETED", 10, null));

        assertDoesNotThrow(() -> executor.execute(task, throttler));
        verify(metrics).recordKeysMigrated(10);
    }

    @Test
    @DisplayName("execute throws MigrationException on thread interruption during sleep")
    void execute_interruptedDuringSleep_throwsMigrationException() throws Exception {
        when(cacheNodeClient.pushRange(any(), anyString(), anyInt(), anyLong(), anyLong()))
                .thenReturn("task-interrupt");
        when(cacheNodeClient.getPushStatus(any(), eq("task-interrupt")))
                .thenReturn(new PushStatusResult("task-interrupt", "IN_PROGRESS", 0, null));
        doThrow(new InterruptedException("interrupted")).when(throttler).waitIfNeeded();

        assertThatThrownBy(() -> executor.execute(task, throttler))
                .isInstanceOf(MigrationException.class)
                .hasMessageContaining("interrupted");
    }
}

