package com.epam.edgefabric.loadbalancer.rebalance.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Status response from GET /internal/rebalance/push-status/{taskId} on a cache node.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PushStatusResult(
        String taskId,
        String status,
        int keysTransferred,
        String errorMessage
) {
    public boolean isCompleted() {
        return "COMPLETED".equals(status);
    }

    public boolean isFailed() {
        return "FAILED".equals(status);
    }
}

