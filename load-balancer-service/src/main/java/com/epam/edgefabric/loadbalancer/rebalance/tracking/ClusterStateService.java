package com.epam.edgefabric.loadbalancer.rebalance.tracking;

import com.epam.edgefabric.loadbalancer.rebalance.model.ClusterState;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

@Service
@Slf4j
public class ClusterStateService {

    private final AtomicReference<ClusterState> state = new AtomicReference<>(ClusterState.NORMAL);
    @Getter
    private volatile boolean paused = false;
    private final ReentrantLock pauseLock = new ReentrantLock();
    private final Condition resumeCondition = pauseLock.newCondition();

    public ClusterState getState() { return state.get(); }

    public void setState(ClusterState newState) {
        ClusterState previous = state.getAndSet(newState);
        if (previous != newState) {
            log.info("Cluster state changed: {} → {}", previous, newState);
        }
    }

    public boolean isRebalancing() { return state.get() == ClusterState.REBALANCING; }

    public void pause() { paused = true; log.info("Rebalancing PAUSED"); }

    public void resume() {
        pauseLock.lock();
        try {
            paused = false;
            resumeCondition.signalAll();
            log.info("Rebalancing RESUMED");
        } finally {
            pauseLock.unlock();
        }
    }

    public void awaitResumeIfPaused() throws InterruptedException {
        if (!paused) return;
        pauseLock.lock();
        try {
            while (paused) {
                log.debug("Migration thread waiting for resume signal...");
                resumeCondition.await();
            }
        } finally {
            pauseLock.unlock();
        }
    }

    public boolean awaitResumeIfPaused(long timeoutMs) throws InterruptedException {
        if (!paused) return true;
        pauseLock.lock();
        try {
            long remaining = timeoutMs;
            while (paused) {
                long before = System.nanoTime();
                boolean signaled = resumeCondition.await(remaining, TimeUnit.MILLISECONDS);
                remaining -= TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before);
                if (!signaled) {
                    log.warn("Circuit breaker pause timed out after {}ms — auto-cancelling migration", timeoutMs);
                    return false;
                }
            }
            return true;
        } finally {
            pauseLock.unlock();
        }
    }

    public long getAdjustedTimeoutMs(long baseTimeoutMs) {
        return switch (state.get()) {
            case NORMAL -> baseTimeoutMs;
            case REBALANCING -> (long) (baseTimeoutMs * 1.5);
            case DEGRADED -> baseTimeoutMs * 2;
        };
    }
}

