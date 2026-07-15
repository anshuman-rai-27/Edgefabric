package com.epam.edgefabric.cache_node_service.service;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.model.PushRangeRequest;
import com.epam.edgefabric.cache_node_service.model.PushRangeStatusResponse;
import com.epam.edgefabric.cache_node_service.util.HashRangeUtils;
import com.epam.edgefabric.hashing.Hashing;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Handles coordinator-only rebalancing: on receipt of a push-range command,
 * this service reads keys from the local store in the given hash range
 * and pushes them directly to the target cache node via HTTP PUT.
 *
 * <p>No data bytes pass through the rebalance-service coordinator.
 * Data flows source-node → target-node directly.
 */
@Service
@Slf4j
public class PushRangeService {

    // Header names — must match CacheHeaders constants in edgefabric-core
    private static final String HEADER_VERSION = "X-Cache-Version";
    private static final String HEADER_EXPIRES = "X-Expiration";

    private enum TaskStatus { IN_PROGRESS, COMPLETED, FAILED }

    private static class PushTask {
        final String taskId;
        final PushRangeRequest request;
        volatile TaskStatus status = TaskStatus.IN_PROGRESS;
        final AtomicInteger keysTransferred = new AtomicInteger(0);
        volatile String errorMessage;

        PushTask(String taskId, PushRangeRequest request) {
            this.taskId = taskId;
            this.request = request;
        }
    }

    private final CacheService cacheService;
    private final Hashing hashing;
    private final RestTemplate restTemplate;
    private final RebalanceCleanupService cleanupService;
    private final ConcurrentHashMap<String, PushTask> pendingTasks = new ConcurrentHashMap<>();

    private final ExecutorService pushExecutor = Executors.newFixedThreadPool(5, r -> {
        Thread t = new Thread(r, "push-range-worker");
        t.setDaemon(true);
        return t;
    });

    public PushRangeService(CacheService cacheService,
                            Hashing hashing,
                            RestTemplate restTemplate,
                            RebalanceCleanupService cleanupService) {
        this.cacheService = cacheService;
        this.hashing = hashing;
        this.restTemplate = restTemplate;
        this.cleanupService = cleanupService;
    }

    /**
     * Submits a push-range task for async execution.
     *
     * @return taskId to poll via {@link #getStatus(String)}
     */
    public String submitPushRange(PushRangeRequest request) {
        String taskId = UUID.randomUUID().toString();
        PushTask task = new PushTask(taskId, request);
        pendingTasks.put(taskId, task);
        pushExecutor.submit(() -> executePush(task));
        log.info("Push-range submitted: taskId={} target={}:{} range=[{},{})",
                taskId, request.targetHost(), request.targetPort(),
                request.rangeStart(), request.rangeEnd());
        return taskId;
    }

    /**
     * Returns the current status of a push-range task, or null if not found.
     */
    public PushRangeStatusResponse getStatus(String taskId) {
        PushTask task = pendingTasks.get(taskId);
        if (task == null) return null;
        return new PushRangeStatusResponse(
                task.taskId,
                task.status.name(),
                task.keysTransferred.get(),
                task.errorMessage
        );
    }

    private void executePush(PushTask task) {
        PushRangeRequest req = task.request;
        String targetBase = "http://" + req.targetHost() + ":" + req.targetPort();
        int failures = 0;

        try {
            Map<String, CacheEntry> store = cacheService.getStore();
            log.info("Push-range executing: taskId={} scanning {} store entries for range [{},{})",
                    task.taskId, store.size(), req.rangeStart(), req.rangeEnd());

            for (Map.Entry<String, CacheEntry> storeEntry : store.entrySet()) {
                String key = storeEntry.getKey();
                long keyHash = Integer.toUnsignedLong(hashing.hash(key));
                if (!HashRangeUtils.isInRange(keyHash, req.rangeStart(), req.rangeEnd())) {
                    continue;
                }
                if (attemptPushKey(targetBase, key, storeEntry.getValue())) {
                    task.keysTransferred.incrementAndGet();
                } else {
                    failures++;
                }
            }

            if (failures > 0) {
                task.errorMessage = failures + " key(s) failed to push to target";
                task.status = TaskStatus.FAILED;
                log.error("Push-range taskId={} FAILED: {}. Transferred={}, Failed={}",
                        task.taskId, task.errorMessage, task.keysTransferred.get(), failures);
                return;
            }

            // Schedule deferred cleanup (default 5 min safety window before deleting source keys)
            cleanupService.scheduleCleanup(req.rangeStart(), req.rangeEnd());
            task.status = TaskStatus.COMPLETED;
            log.info("Push-range taskId={} COMPLETED: {} keys transferred to {}:{}",
                    task.taskId, task.keysTransferred.get(), req.targetHost(), req.targetPort());

        } catch (Exception e) {
            task.errorMessage = e.getMessage();
            task.status = TaskStatus.FAILED;
            log.error("Push-range taskId={} FAILED with exception: {}", task.taskId, e.getMessage(), e);
        }
    }

    /**
     * Attempts to push a single key to the target node.
     *
     * @return true if successful, false on failure (failure is logged internally)
     */
    private boolean attemptPushKey(String targetBase, String key, CacheEntry entry) {
        try {
            pushKey(targetBase, key, entry);
            return true;
        } catch (Exception e) {
            log.warn("Push-range: failed to push key '{}' to target {}: {}", key, targetBase, e.getMessage());
            return false;
        }
    }

    private void pushKey(String targetBase, String key, CacheEntry entry) {
        HttpHeaders headers = new HttpHeaders();
        String contentType = entry.getContentType() != null
                ? entry.getContentType()
                : MediaType.APPLICATION_OCTET_STREAM_VALUE;
        headers.setContentType(MediaType.parseMediaType(contentType));
        headers.set(HEADER_VERSION, String.valueOf(entry.getVersion()));
        if (entry.getTtl() > 0) {
            headers.set(HEADER_EXPIRES, String.valueOf(entry.getTtl()));
        }
        byte[] data = entry.getValue() != null ? entry.getValue() : new byte[0];
        HttpEntity<byte[]> request = new HttpEntity<>(data, headers);
        restTemplate.exchange(targetBase + "/cache/" + key, HttpMethod.PUT, request, Void.class);
    }

    @PreDestroy
    public void shutdown() {
        pushExecutor.shutdownNow();
        log.info("PushRangeService executor shut down");
    }
}

