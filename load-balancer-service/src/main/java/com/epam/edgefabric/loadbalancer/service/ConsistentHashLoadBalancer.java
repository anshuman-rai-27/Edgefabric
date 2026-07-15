package com.epam.edgefabric.loadbalancer.service;

import com.epam.edgefabric.loadbalancer.exception.CacheValidationException;
import com.epam.edgefabric.loadbalancer.exception.ServiceUnavailableException;
import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.common.model.CacheWriteResult;
import com.epam.edgefabric.common.model.StoredValue;
import com.epam.edgefabric.loadbalancer.strategy.NodeSelectionStrategy;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import org.slf4j.MDC;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicInteger;

@Service
@Slf4j
public class ConsistentHashLoadBalancer implements LoadBalancingService {

    private final NodeSelectionStrategy nodeSelectionStrategy;
    private final ReadRepairService readRepairService;
    private final CacheNodeClient cacheNodeClient;
    private final long defaultTtlMs;
    private final Executor ioExecutor;
    private final MeterRegistry meterRegistry;
    private final Timer readTimer;
    private final Timer writeTimer;
    private final Counter keysMigratedCounter;
    private final Counter batchFailuresCounter;

    private static final long MAX_CACHE_SIZE_BYTES = 2L * 1024 * 1024;
    private static final long NODE_CALL_TIMEOUT_MS = 3000;
    private static final String CORRELATION_ID_KEY = "correlationId";

    public ConsistentHashLoadBalancer(
            NodeSelectionStrategy nodeSelectionStrategy,
            ReadRepairService readRepairService,
            CacheNodeClient cacheNodeClient,
            @Value("${cache.default-ttl-ms:150000}") long defaultTtlMs,
            @Qualifier("cacheNodeIOExecutor") Executor ioExecutor,
            MeterRegistry meterRegistry) {
        this.nodeSelectionStrategy = nodeSelectionStrategy;
        this.readRepairService = readRepairService;
        this.cacheNodeClient = cacheNodeClient;
        this.defaultTtlMs = defaultTtlMs;
        this.ioExecutor = ioExecutor;
        this.meterRegistry = meterRegistry;
        this.readTimer = meterRegistry.timer("lb_operation_duration_seconds", "operation", "read", "step", "quorum-read");
        this.writeTimer = meterRegistry.timer("lb_operation_duration_seconds", "operation", "write", "step", "quorum-write");
        this.keysMigratedCounter = Counter.builder("keys_migrated_total")
                .description("Cache keys successfully written across nodes")
                .register(meterRegistry);
        this.batchFailuresCounter = Counter.builder("batch_failures_total")
                .description("Individual node write failures during cache operations")
                .register(meterRegistry);
    }

    @Override
    public Optional<StoredValue> read(String key) {
        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            validateKey(key);
            List<CacheNode> nodes = selectNodesOrThrow(key);
            int rQuorum = calculateQuorum(nodes.size());

            Map<String, StoredValue> nodeResponses = new ConcurrentHashMap<>();
            Set<String> reachableNodes = ConcurrentHashMap.newKeySet();
            StoredValue latestValue = fetchLatestValueParallel(key, nodes, nodeResponses, reachableNodes);

            if (reachableNodes.size() < rQuorum) {
                throw new ServiceUnavailableException(
                        "Read quorum not reached for key: " + key +
                                ". Reachable: " + reachableNodes.size() + "/" + rQuorum);
            }

            if (nodeResponses.isEmpty()) {
                return Optional.empty();
            }

            readRepairService.repairIfNeeded(key, nodes, nodeResponses, latestValue);
            return Optional.ofNullable(latestValue);
        } finally {
            sample.stop(readTimer);
        }
    }

    @Override
    public CacheWriteResult write(String key, StoredValue value) {
        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            validateKey(key);
            validateCacheValue(value);

            List<CacheNode> nodes = selectNodesOrThrow(key);
            int wQuorum = calculateQuorum(nodes.size());

            StoredValue versionedValue = value.toBuilder()
                    .version(System.currentTimeMillis())
                    .ttl(value.getTtl() != null ? value.getTtl() : defaultTtlMs)
                    .build();

            String correlationId = MDC.get(CORRELATION_ID_KEY);
            List<CompletableFuture<Optional<CacheWriteResult>>> futures = nodes.stream()
                    .map(node -> CompletableFuture.supplyAsync(
                                    withMdc(correlationId, () -> cacheNodeClient.write(node, key, versionedValue)),
                                    ioExecutor)
                            .orTimeout(NODE_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                            .exceptionally(ex -> {
                                log.warn("Parallel write failed for node {}: {}", node.getNodeId(), ex.getMessage());
                                return Optional.empty();
                            }))
                    .toList();

            List<CacheWriteResult> results = collectQuorumResults(futures, wQuorum, keysMigratedCounter, batchFailuresCounter);

            if (results.size() < wQuorum) {
                throw new ServiceUnavailableException(
                        "Write quorum not reached for key: " + key +
                                ". Got " + results.size() + "/" + wQuorum);
            }

            return results.contains(CacheWriteResult.CREATED)
                    ? CacheWriteResult.CREATED
                    : CacheWriteResult.UPDATED;
        } finally {
            sample.stop(writeTimer);
        }
    }

    /**
     * Waits for write results, returning as soon as {@code wQuorum} successes arrive
     * OR all futures have settled — whichever comes first.
     *
     * The remaining in-flight writes continue in the background so all replicas are
     * eventually written to, without making the caller wait for the slowest node.
     *
     * Before: futures.stream().map(CompletableFuture::join) — processed in order,
     *         always waited for max(t1, t2, t3).
     * After:  whenComplete callbacks on every future — unblocks on the 2nd ACK,
     *         total wait = second-fastest of (t1, t2, t3).
     */
    private List<CacheWriteResult> collectQuorumResults(
            List<CompletableFuture<Optional<CacheWriteResult>>> futures, int wQuorum,
            Counter successCounter, Counter failureCounter) {

        int totalNodes = futures.size();
        AtomicInteger completedCount = new AtomicInteger(0);
        List<CacheWriteResult> results = Collections.synchronizedList(new ArrayList<>());
        CompletableFuture<Void> quorumSignal = new CompletableFuture<>();

        futures.forEach(f -> f.whenComplete((opt, ex) -> {
            if (opt.isPresent()) {
                results.add(opt.get());
                successCounter.increment();
            } else {
                // opt is empty (timeout/exception mapped to Optional.empty() by exceptionally)
                failureCounter.increment();
            }
            int done = completedCount.incrementAndGet();
            if (results.size() >= wQuorum || done == totalNodes) {
                quorumSignal.complete(null);
            }
        }));

        quorumSignal.join();
        return new ArrayList<>(results);
    }


    private StoredValue fetchLatestValueParallel(String key, List<CacheNode> nodes,
                                                 Map<String, StoredValue> nodeResponses,
                                                 Set<String> reachableNodes) {
        String correlationId = MDC.get(CORRELATION_ID_KEY);
        List<CompletableFuture<Void>> futures = nodes.stream()
                .map(node -> CompletableFuture.supplyAsync(
                                withMdc(correlationId, () -> cacheNodeClient.read(node, key)),
                                ioExecutor)
                        .orTimeout(NODE_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        .thenAccept(opt -> {
                            reachableNodes.add(node.getNodeId());
                            opt.ifPresent(value -> nodeResponses.put(node.getNodeId(), value));
                        })
                        .exceptionally(ex -> {
                            log.warn("Parallel read failed for node {}: {}", node.getNodeId(), ex.getMessage());
                            return null;
                        }))
                .toList();

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

        return nodeResponses.values().stream()
                .max(Comparator.comparingLong(StoredValue::getVersion))
                .orElse(null);
    }

    private <T> Supplier<T> withMdc(String correlationId, Supplier<T> action) {
        return () -> {
            if (correlationId != null) {
                MDC.put(CORRELATION_ID_KEY, correlationId);
            } else {
                MDC.remove(CORRELATION_ID_KEY);
            }
            try {
                return action.get();
            } finally {
                MDC.remove(CORRELATION_ID_KEY);
            }
        };
    }

    private void validateCacheValue(StoredValue value) {
        if (value == null || value.getData() == null) {
            throw new CacheValidationException("Cache value and data must not be null");
        }
        if (value.getData().length > MAX_CACHE_SIZE_BYTES) {
            throw new CacheValidationException(
                    "Cache value size exceeds maximum allowed of " + MAX_CACHE_SIZE_BYTES + " bytes");
        }
    }

    private List<CacheNode> selectNodesOrThrow(String key) {
        List<CacheNode> nodes = nodeSelectionStrategy.selectNodes(key);
        if (nodes.isEmpty()) {
            throw new ServiceUnavailableException("No cache nodes available for key: " + key);
        }
        return nodes;
    }

    private int calculateQuorum(int nodeCount) {
        return (nodeCount / 2) + 1;
    }

    /**
     * Validates that the key (the path variable part) is not blank or contains whitespace.
     * Throws CacheValidationException if invalid.
     */
    private void validateKey(String joinedKey) {
        // Expecting joinedKey in the format clientId:cacheSpace:key
        String[] parts = joinedKey.split(":", 3);
        if (parts.length < 3) {
            throw new CacheValidationException("Key format invalid. Expected clientId:cacheSpace:key");
        }
        String key = parts[2];
        // Avoid regex for whitespace check to prevent ReDoS
        if (key == null || key.trim().isEmpty() || containsWhitespace(key)) {
            throw new CacheValidationException("Key path variable must not be blank, empty, or contain any whitespace.");
        }
    }

    /**
     * Checks if the string contains any whitespace character (space, tab, newline, etc.)
     */
    private boolean containsWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) {
                return true;
            }
        }
        return false;
    }
}
