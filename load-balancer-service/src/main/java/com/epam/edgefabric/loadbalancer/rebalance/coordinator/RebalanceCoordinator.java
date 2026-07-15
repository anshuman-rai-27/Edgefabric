package com.epam.edgefabric.loadbalancer.rebalance.coordinator;

import com.epam.edgefabric.common.event.NodeAddedEvent;
import com.epam.edgefabric.common.event.NodeRemovedEvent;
import com.epam.edgefabric.loadbalancer.rebalance.config.RebalanceProperties;
import com.epam.edgefabric.loadbalancer.rebalance.model.RebalanceContext;
import com.epam.edgefabric.loadbalancer.rebalance.model.RebalanceStatus;
import com.epam.edgefabric.loadbalancer.rebalance.throttle.MigrationThrottler;
import com.epam.edgefabric.loadbalancer.rebalance.tracking.ClusterStateService;
import com.epam.edgefabric.loadbalancer.rebalance.tracking.ProgressTracker;
import com.epam.edgefabric.loadbalancer.rebalance.tracking.RingStateTracker;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@Service
@Slf4j
public class RebalanceCoordinator {

    private final RingStateTracker ringStateTracker;
    private final RebalanceStrategy strategy;
    private final ProgressTracker progressTracker;
    private final MigrationThrottler throttler;
    private final ClusterStateService clusterStateService;
    private final RebalanceProperties properties;

    private final AtomicBoolean rebalanceInProgress = new AtomicBoolean(false);
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicReference<Set<String>> unavailableNodeIds = new AtomicReference<>(Set.of());

    private final ScheduledExecutorService debounceScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "rebalance-debounce");
        t.setDaemon(true);
        return t;
    });
    private final AtomicReference<ScheduledFuture<?>> pendingDebounce = new AtomicReference<>();

    public RebalanceCoordinator(RingStateTracker ringStateTracker,
                                RebalanceStrategy strategy,
                                ProgressTracker progressTracker,
                                MigrationThrottler throttler,
                                ClusterStateService clusterStateService,
                                RebalanceProperties properties) {
        this.ringStateTracker = ringStateTracker;
        this.strategy = strategy;
        this.progressTracker = progressTracker;
        this.throttler = throttler;
        this.clusterStateService = clusterStateService;
        this.properties = properties;
    }

    @EventListener
    @Order(10)
    public void onNodeAdded(NodeAddedEvent event) {
        if (!properties.isEnabled()) return;
        log.info("RebalanceCoordinator: Node {} added — scheduling rebalance",
                event.getCacheNode().getNodeId());
        unavailableNodeIds.set(Set.of());
        scheduleRebalance();
    }

    @EventListener
    @Order(10)
    public void onNodeRemoved(NodeRemovedEvent event) {
        if (!properties.isEnabled()) return;
        String removedNodeId = event.getCacheNode().getNodeId();
        log.info("RebalanceCoordinator: Node {} removed — scheduling rebalance", removedNodeId);
        unavailableNodeIds.updateAndGet(existing -> {
            Set<String> updated = new HashSet<>(existing);
            updated.add(removedNodeId);
            return Set.copyOf(updated);
        });
        scheduleRebalance();
    }

    public synchronized void scheduleRebalance() {
        ScheduledFuture<?> existing = pendingDebounce.get();
        if (existing != null) existing.cancel(false);
        ScheduledFuture<?> next = debounceScheduler.schedule(
                this::executeRebalance, properties.getDebounceMs(), TimeUnit.MILLISECONDS);
        pendingDebounce.set(next);
    }

    private void executeRebalance() {
        if (!rebalanceInProgress.compareAndSet(false, true)) {
            log.info("Rebalance already in progress — skipping");
            return;
        }
        cancelled.set(false);
        try {
            RebalanceContext context = new RebalanceContext(unavailableNodeIds.get(), cancelled::get);
            strategy.execute(context);
        } finally {
            unavailableNodeIds.set(Set.of());
            rebalanceInProgress.set(false);
        }
    }

    public void triggerRebalance() {
        ringStateTracker.captureBeforeSnapshot();
        scheduleRebalance();
    }

    @PreDestroy
    public void shutdown() {
        debounceScheduler.shutdownNow();
    }

    public void cancelRebalance() {
        cancelled.set(true);
        clusterStateService.resume();
        log.info("Rebalance cancellation requested");
    }

    public void pauseRebalance() { clusterStateService.pause(); }
    public void resumeRebalance() { clusterStateService.resume(); }
    public boolean isRebalanceInProgress() { return rebalanceInProgress.get(); }

    public RebalanceStatus getStatus() {
        return progressTracker.buildStatus(clusterStateService.getState(), throttler.getCurrentDelayMs());
    }
}

