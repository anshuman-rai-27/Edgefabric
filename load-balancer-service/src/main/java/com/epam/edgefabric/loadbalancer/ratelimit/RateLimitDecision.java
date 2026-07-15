package com.epam.edgefabric.loadbalancer.ratelimit;

import lombok.Builder;
import lombok.Getter;

/**
 * Result of a rate-limit check. Contains allow/reject decision and metadata.
 */
@Getter
@Builder
public class RateLimitDecision {

    private final boolean allowed;
    private final String reason;
    private final long retryAfterSeconds;
    private final String clientId;
    private final OperationType operationType;

    public static RateLimitDecision allow() {
        return RateLimitDecision.builder().allowed(true).build();
    }

    public static RateLimitDecision reject(String clientId, OperationType operationType,
                                           String reason, long retryAfterSeconds) {
        return RateLimitDecision.builder()
                .allowed(false)
                .clientId(clientId)
                .operationType(operationType)
                .reason(reason)
                .retryAfterSeconds(retryAfterSeconds)
                .build();
    }
}

