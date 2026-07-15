package com.epam.edgefabric.loadbalancer.rebalance.migration;

import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.loadbalancer.rebalance.config.RebalanceProperties;
import com.epam.edgefabric.loadbalancer.rebalance.metrics.RebalanceMetrics;
import com.epam.edgefabric.loadbalancer.rebalance.model.MigrationException;
import com.epam.edgefabric.loadbalancer.rebalance.model.MigrationTask;
import com.epam.edgefabric.loadbalancer.rebalance.model.PushStatusResult;
import com.epam.edgefabric.loadbalancer.rebalance.service.RebalanceCacheNodeClient;
import com.epam.edgefabric.loadbalancer.rebalance.throttle.MigrationThrottler;
import com.epam.edgefabric.loadbalancer.rebalance.tracking.ProgressTracker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Coordinator-only migration executor.
 * Issues a single POST /internal/rebalance/push-range command to the source cache node,
 * then polls GET /internal/rebalance/push-status/{taskId} until the source node reports
 * completion or failure. No data bytes pass through this service.
 */
@Service
@Slf4j
public class DefaultMigrationExecutor implements MigrationExecutor {

    private final RebalanceCacheNodeClient cacheNodeClient;
    private final RebalanceProperties properties;
    private final ProgressTracker progressTracker;
    private final RebalanceMetrics metrics;

    public DefaultMigrationExecutor(RebalanceCacheNodeClient cacheNodeClient,
                                    RebalanceProperties properties,
                                    ProgressTracker progressTracker,
                                    RebalanceMetrics metrics) {
        this.cacheNodeClient = cacheNodeClient;
        this.properties = properties;
        this.progressTracker = progressTracker;
        this.metrics = metrics;
    }

    @Override
    public void execute(MigrationTask task, MigrationThrottler throttler) throws MigrationException {
        CacheNode source = task.source();
        CacheNode target = task.target();
        log.info("Initiating push-range: {} → {} for range [{}, {})",
                source.getNodeId(), target.getNodeId(), task.rangeStart(), task.rangeEnd());

        String taskId;
        try {
            taskId = cacheNodeClient.pushRange(
                    source, target.getHost(), target.getPort(),
                    task.rangeStart(), task.rangeEnd());
        } catch (Exception e) {
            throw new MigrationException("Failed to initiate push-range for task " + task.id(), e);
        }

        log.info("Push-range command sent: taskId={} source={} → target={}",
                taskId, source.getNodeId(), target.getNodeId());

        int maxPolls = properties.getPushRangeMaxPollAttempts();
        long pollIntervalMs = properties.getPushRangePollIntervalMs();

        for (int i = 0; i < maxPolls; i++) {
            try {
                PushStatusResult status = cacheNodeClient.getPushStatus(source, taskId);

                if (status.isCompleted()) {
                    progressTracker.recordBatchTransfer(status.keysTransferred(), 0);
                    metrics.recordKeysMigrated(status.keysTransferred());
                    log.info("Push-range COMPLETED: taskId={} keysTransferred={}",
                            taskId, status.keysTransferred());
                    return;
                }

                if (status.isFailed()) {
                    throw new MigrationException("Push-range failed on source node "
                            + source.getNodeId() + ": " + status.errorMessage());
                }

                throttler.waitIfNeeded();
                Thread.sleep(pollIntervalMs);

            } catch (MigrationException e) {
                throw e;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new MigrationException(
                        "Migration interrupted while polling push-range status for taskId=" + taskId, e);
            } catch (Exception e) {
                log.warn("Transient error polling push-status for taskId={} (attempt {}/{}): {}",
                        taskId, i + 1, maxPolls, e.getMessage());
            }
        }

        throw new MigrationException("Push-range timed out after " + maxPolls + " polls for task "
                + task.id() + " (taskId=" + taskId + ")");
    }
}

