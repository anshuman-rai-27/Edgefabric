package com.epam.edgefabric.cache_node_service.swim.detection;

import com.epam.edgefabric.cache_node_service.swim.config.SwimConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class SuspicionTimer {

    private static final Logger log = LoggerFactory.getLogger(SuspicionTimer.class);

    private final SwimConfig config;


    private final ConcurrentHashMap<String, SuspicionEntry> timers
            = new ConcurrentHashMap<>();

    private static class SuspicionEntry {
        final String nodeId;
        final long startedAt;
        final long expiresAt;
        final long timeoutMs;

        SuspicionEntry(String nodeId, long startedAt, long timeoutMs) {
            this.nodeId = nodeId;
            this.startedAt = startedAt;
            this.expiresAt = startedAt + timeoutMs;
            this.timeoutMs = timeoutMs;
        }

        boolean isExpired() {
            return System.currentTimeMillis() >= expiresAt;
        }

        long remainingMs() {
            return Math.max(0, expiresAt - System.currentTimeMillis());
        }
    }

    public SuspicionTimer(SwimConfig config) {
        this.config = config;
    }

    public void startTimer(String nodeId, int clusterSize) {
        timers.computeIfAbsent(nodeId, id -> {
            long timeout = config.calculateSuspicionTimeout(clusterSize);
            SuspicionEntry entry = new SuspicionEntry(id,
                    System.currentTimeMillis(), timeout);

            log.warn("Suspicion timer STARTED for {} — expires in {}ms " +
                    "(at {})", nodeId, timeout, entry.expiresAt);

            return entry;
        });
    }

    public void cancelTimer(String nodeId) {
        SuspicionEntry removed = timers.remove(nodeId);
        if (removed != null) {
            log.info("Suspicion timer CANCELLED for {} (was running for {}ms)",
                    nodeId,
                    System.currentTimeMillis() - removed.startedAt);
        }
    }

    public List<String> checkExpiredTimers() {
        List<String> expired = new ArrayList<>();
        long now = System.currentTimeMillis();

        timers.forEach((nodeId, entry) -> {
            if (now >= entry.expiresAt) {
                expired.add(nodeId);
            }
        });

        for (String nodeId : expired) {
            SuspicionEntry entry = timers.remove(nodeId);
            if (entry != null) {
                log.error("Suspicion timer EXPIRED for {} — declaring DEAD. " +
                                "Timer ran for {}ms (timeout was {}ms)",
                        nodeId,
                        now - entry.startedAt,
                        entry.timeoutMs);
            }
        }

        return expired;
    }

    public boolean hasTimer(String nodeId) {
        return timers.containsKey(nodeId);
    }

    public int activeTimerCount() {
        return timers.size();
    }

    public long getRemainingMs(String nodeId) {
        SuspicionEntry entry = timers.get(nodeId);
        if (entry == null) return -1;
        return entry.remainingMs();
    }

    public void cancelAll() {
        int count = timers.size();
        timers.clear();
        if (count > 0) {
            log.info("Cancelled all {} suspicion timers (shutdown)", count);
        }
    }
}
