package com.epam.edgefabric.loadbalancer.rebalance.service;

import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.loadbalancer.rebalance.model.PushStatusResult;

/**
 * HTTP client for communicating with cache nodes during rebalancing.
 * Coordinator-only pattern: issues commands and polls status.
 * No data bytes pass through this service.
 */
public interface RebalanceCacheNodeClient {

    /**
     * Instructs the source node to push all keys in the given hash range directly
     * to the target node. Returns immediately with a taskId for status polling.
     */
    String pushRange(CacheNode source, String targetHost, int targetPort,
                     long rangeStart, long rangeEnd);

    /**
     * Polls the current status of a previously submitted push-range task.
     */
    PushStatusResult getPushStatus(CacheNode source, String taskId);
}

