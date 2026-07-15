package com.epam.edgefabric.cache_node_service.model;

/**
 * Request body for POST /internal/rebalance/push-range.
 * Instructs this cache node to transfer all keys in the given hash range
 * directly to the specified target node, without any intermediary.
 */
public record PushRangeRequest(
        String targetHost,
        int targetPort,
        long rangeStart,
        long rangeEnd
) {}

