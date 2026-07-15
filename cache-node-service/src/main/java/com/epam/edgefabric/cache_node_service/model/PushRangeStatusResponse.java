package com.epam.edgefabric.cache_node_service.model;

/**
 * Response body for GET /internal/rebalance/push-status/{taskId}.
 * Reports the current state of an async push-range operation.
 */
public record PushRangeStatusResponse(
        String taskId,
        String status,
        int keysTransferred,
        String errorMessage
) {}

