package com.epam.edgefabric.cache_node_service.service.write;

import com.epam.edgefabric.cache_node_service.dto.LoadBalancerRequest;
import com.epam.edgefabric.cache_node_service.dto.WriteDecision;
import com.epam.edgefabric.cache_node_service.model.CacheEntry;

import java.util.Optional;

public interface CacheWritePolicy {
    WriteDecision evaluate(Optional<CacheEntry> existing, LoadBalancerRequest incoming);
}

