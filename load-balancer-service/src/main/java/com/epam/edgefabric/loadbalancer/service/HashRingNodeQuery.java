package com.epam.edgefabric.loadbalancer.service;

import com.epam.edgefabric.consistenthashing.ConsistentHashRing;
import com.epam.edgefabric.common.dto.RegisteredCacheNodeResponse;
import com.epam.edgefabric.common.model.CacheNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
public class HashRingNodeQuery implements NodeQueryService{

    private final ConsistentHashRing<CacheNode> consistentHashRing;

    @Override
    public List<RegisteredCacheNodeResponse> getRegisteredNodes() {
        return consistentHashRing.getAllNodes().stream()
                .map(node -> new RegisteredCacheNodeResponse(
                        node.getNodeId(),
                        node.getHost(),
                        node.getPort()
                ))
                .toList();
    }
}
