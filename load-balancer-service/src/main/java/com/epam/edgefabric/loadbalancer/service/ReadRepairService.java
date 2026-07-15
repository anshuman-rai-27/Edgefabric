package com.epam.edgefabric.loadbalancer.service;


import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.common.model.StoredValue;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

@Slf4j
@Service
public class ReadRepairService {

    private final ConcurrentHashMap<String, Long> recentRepairs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, PendingRepair> pendingRepairs = new ConcurrentHashMap<>();

    private final CacheNodeClient cacheNodeClient;
    private final Executor readRepairExecutor;
    private final long dedupWindowMs;
    private final int maxRetryAttempts;
    private final MeterRegistry meterRegistry;

    public ReadRepairService(
            CacheNodeClient cacheNodeClient,
            @Qualifier("readRepairExecutor") Executor readRepairExecutor,
            @Value("${cache.repair.dedup-window-ms:60000}") long dedupWindowMs,
            @Value("${cache.repair.max-retry-attempts:10}") int maxRetryAttempts,
            MeterRegistry meterRegistry) {
        this.cacheNodeClient = cacheNodeClient;
        this.readRepairExecutor = readRepairExecutor;
        this.dedupWindowMs = dedupWindowMs;
        this.maxRetryAttempts = maxRetryAttempts;
        this.meterRegistry = meterRegistry;
    }

    public void repairIfNeeded(String key, List<CacheNode> nodes,
                               Map<String, StoredValue> nodeResponses,
                               StoredValue latestValue) {
        // Fast path: if every responding node has the latest version, no repair needed
        if (nodeResponses.size() == nodes.size() &&
                nodeResponses.values().stream().allMatch(v -> v.getVersion() == latestValue.getVersion())) {
            return;
        }

        for (CacheNode node : nodes) {
            StoredValue nodeValue = nodeResponses.get(node.getNodeId());
            boolean stale = nodeValue == null || nodeValue.isOlderThan(latestValue);
            if (stale) {
                CompletableFuture.runAsync(
                                () -> handleRepair(node, key, latestValue), readRepairExecutor)
                        .exceptionally(ex -> {
                            log.error("Async repair failed for key '{}' on node '{}': {}",
                                    key, node.getNodeId(), ex.getMessage());
                            return null;
                        });
            }
        }
    }

    private void handleRepair(CacheNode node, String key, StoredValue value) {
        String dedupKey = buildDedupKey(node.getNodeId(), key);

        long now = System.currentTimeMillis();
        Long lastRepair = recentRepairs.get(dedupKey);
        if (lastRepair != null && (now - lastRepair) < dedupWindowMs) {
            log.debug("Skipping repair for key '{}' on node '{}' — within dedup window",
                    key, node.getNodeId());
            return;
        }
        recentRepairs.put(dedupKey, now);

        boolean success = executeRepair(node, key, value);
        if (success) {
            pendingRepairs.remove(dedupKey);
        } else {
            log.info("Node '{}' unreachable. Queuing pending repair for key '{}'",
                    node.getNodeId(), key);
            pendingRepairs.put(dedupKey, new PendingRepair(node, key, value, 0));
        }
    }

    private boolean executeRepair(CacheNode node, String key, StoredValue value) {
        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            var current = cacheNodeClient.read(node, key);
            if (current.isPresent() && !current.get().isOlderThan(value)) {
                log.debug("Node '{}' already up-to-date for key '{}'", node.getNodeId(), key);
                return true;
            }
        } catch (Exception e) {
            log.debug("Could not read current value from node '{}' for repair: {}", node.getNodeId(), e.getMessage());
        }

        boolean success = cacheNodeClient.write(node, key, value).isPresent();
        if (success) {
            log.info("Read repair applied for key '{}' on node '{}'", key, node.getNodeId());
        }
        sample.stop(meterRegistry.timer("lb_operation_duration_seconds", "operation", "repair", "step", "read-repair"));
        return success;
    }

    @Scheduled(fixedDelayString = "${cache.repair.retry-delay-ms:30000}")
    public void retryPendingRepairs() {
        if (pendingRepairs.isEmpty()) return;

        pendingRepairs.forEach((dedupKey, repair) -> {
            if (repair.attempts() >= maxRetryAttempts) {
                pendingRepairs.remove(dedupKey);
                log.warn("Giving up repair for key '{}' on node '{}' after {} attempts",
                        repair.key(), repair.node().getNodeId(), repair.attempts());
                return;
            }

            log.info("Retrying pending repair: key='{}' node='{}' attempt={}/{}",
                    repair.key(), repair.node().getNodeId(),
                    repair.attempts() + 1, maxRetryAttempts);

            if (executeRepair(repair.node(), repair.key(), repair.value())) {
                pendingRepairs.remove(dedupKey);
                log.info("Pending repair resolved: key='{}' node='{}'",
                        repair.key(), repair.node().getNodeId());
            } else {
                pendingRepairs.put(dedupKey, repair.withIncrementedAttempts());
            }
        });
    }

    @Scheduled(fixedDelayString = "${cache.repair.dedup-cleanup-ms:60000}")
    public void cleanupExpiredDeduplicationEntries() {
        if (recentRepairs.isEmpty()) return;

        long now = System.currentTimeMillis();
        recentRepairs.entrySet().removeIf(
                entry -> (now - entry.getValue()) >= dedupWindowMs);
    }

    private String buildDedupKey(String nodeId, String cacheKey) {
        return nodeId + "::" + cacheKey;
    }

    record PendingRepair(CacheNode node, String key, StoredValue value, int attempts) {
        PendingRepair withIncrementedAttempts() {
            return new PendingRepair(node, key, value, attempts + 1);
        }
    }
}