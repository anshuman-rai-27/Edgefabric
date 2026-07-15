package com.epam.edgefabric.loadbalancer.ratelimit;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Core rate-limit decision engine. Aggregates local counters with peer counters
 * received via MQTT and applies the sliding window formula to decide allow/reject.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DistributedRateLimitService {

    private final RateLimitStore rateLimitStore;
    private final RateLimitProperties properties;
    private final RateLimitMetrics metrics;

    /**
     * Check whether a request from the given clientId should be allowed.
     *
     * @param clientId      the client identifier from the URL path
     * @param operationType READ or WRITE
     * @return decision containing allow/reject + retry-after metadata
     */
    public RateLimitDecision checkRateLimit(String clientId, OperationType operationType) {
        // 1. Check global cap first (cheapest — single counter)
        RateLimitDecision globalDecision = checkGlobalLimit(clientId, operationType);
        if (!globalDecision.isAllowed()) {
            return globalDecision;
        }

        // 2. Check per-client limit
        RateLimitDecision clientDecision = checkClientLimit(clientId, operationType);
        if (!clientDecision.isAllowed()) {
            return clientDecision;
        }

        // 3. Allowed — increment counters
        incrementCounters(clientId, operationType);
        return RateLimitDecision.allow();
    }

    private RateLimitDecision checkGlobalLimit(String clientId, OperationType operationType) {
        double localGlobalCount = rateLimitStore.getGlobalCounter().getWeightedCount();
        double peerGlobalCount = getPeerGlobalCount();
        double totalGlobal = localGlobalCount + peerGlobalCount;

        if (totalGlobal >= properties.getGlobalRequestsPerSecond()) {
            log.warn("Global rate limit exceeded. Total: {}, Limit: {}",
                    totalGlobal, properties.getGlobalRequestsPerSecond());
            metrics.recordRejection(clientId, operationType, "global_cap");
            return RateLimitDecision.reject(clientId, operationType, "global_cap", 1);
        }
        return RateLimitDecision.allow();
    }

    private RateLimitDecision checkClientLimit(String clientId, OperationType operationType) {
        int limit = (operationType == OperationType.WRITE)
                ? properties.getWriteRequestsPerMinute()
                : properties.getReadRequestsPerMinute();

        double localCount = getLocalClientCount(clientId, operationType);
        double peerCount = getPeerClientCount(clientId, operationType);
        double totalCount = localCount + peerCount;

        if (totalCount >= limit) {
            long retryAfterSeconds = calculateRetryAfter();
            log.warn("Per-client {} rate limit exceeded for clientId={}. Total: {}, Limit: {}",
                    operationType, clientId, totalCount, limit);
            metrics.recordRejection(clientId, operationType, "per_client");
            return RateLimitDecision.reject(clientId, operationType, "per_client", retryAfterSeconds);
        }
        return RateLimitDecision.allow();
    }

    private void incrementCounters(String clientId, OperationType operationType) {
        // Increment per-client counter
        if (operationType == OperationType.WRITE) {
            rateLimitStore.getWriteCounter(clientId).increment();
        } else {
            rateLimitStore.getReadCounter(clientId).increment();
        }
        // Increment global counter
        rateLimitStore.getGlobalCounter().increment();
    }

    private double getLocalClientCount(String clientId, OperationType operationType) {
        if (operationType == OperationType.WRITE) {
            return rateLimitStore.getWriteCounter(clientId).getWeightedCount();
        } else {
            return rateLimitStore.getReadCounter(clientId).getWeightedCount();
        }
    }

    private double getPeerClientCount(String clientId, OperationType operationType) {
        double total = 0;
        long now = System.currentTimeMillis();

        for (Map.Entry<String, RateLimitStore.PeerState> entry : rateLimitStore.getPeerStates().entrySet()) {
            RateLimitStore.PeerState peer = entry.getValue();
            Map<String, RateLimitSyncPayload.ClientCounters> perClient = peer.getPerClient();

            if ((now - peer.getTimestamp()) > properties.getPeerStaleThresholdMs()
                    || perClient == null || !perClient.containsKey(clientId)) {
                continue;
            }

            RateLimitSyncPayload.ClientCounters counters = perClient.get(clientId);
            long windowStart = peer.getPerClientWindowStart();
            double elapsedRatio = (now - windowStart) / 60_000.0;
            elapsedRatio = Math.clamp(elapsedRatio, 0.0, 1.0);

            if (operationType == OperationType.WRITE) {
                total += counters.getWriteCurrCount() + counters.getWritePrevCount() * (1.0 - elapsedRatio);
            } else {
                total += counters.getReadCurrCount() + counters.getReadPrevCount() * (1.0 - elapsedRatio);
            }
        }
        return total;
    }

    private double getPeerGlobalCount() {
        double total = 0;
        long now = System.currentTimeMillis();

        for (Map.Entry<String, RateLimitStore.PeerState> entry : rateLimitStore.getPeerStates().entrySet()) {
            RateLimitStore.PeerState peer = entry.getValue();

            if ((now - peer.getTimestamp()) > properties.getPeerStaleThresholdMs()) {
                continue;
            }

            long windowStart = peer.getGlobalWindowStart();
            double elapsedRatio = (now - windowStart) / 1_000.0;
            elapsedRatio = Math.clamp(elapsedRatio, 0.0, 1.0);

            total += peer.getGlobalCurrCount() + peer.getGlobalPrevCount() * (1.0 - elapsedRatio);
        }
        return total;
    }

    /**
     * Calculate Retry-After in seconds — time until current per-client window expires.
     */
    private long calculateRetryAfter() {
        long now = System.currentTimeMillis();
        long windowStart = now - (now % 60_000L);
        long windowEnd = windowStart + 60_000L;
        long remainingMs = windowEnd - now;
        return Math.max(1, remainingMs / 1000);
    }
}

