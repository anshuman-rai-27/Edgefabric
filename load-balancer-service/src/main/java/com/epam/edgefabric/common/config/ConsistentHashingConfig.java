package com.epam.edgefabric.common.config;

import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.consistenthashing.ConsistentHashRing;
import com.epam.edgefabric.consistenthashing.ConsistentHashRingImpl;
import com.epam.edgefabric.hashing.Hashing;
import com.epam.edgefabric.hashing.HashingAlgorithm;
import com.epam.edgefabric.hashing.HashingProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ConsistentHashingConfig {

    @Value("${consistent.hash.virtual-nodes:100}")
    private int virtualNodesPerNode;

    @Bean
    public ConsistentHashRing<CacheNode> consistentHashRing() {
        Hashing hashing = HashingProvider.getInstance(HashingAlgorithm.MURMUR3);
        return new ConsistentHashRingImpl<>(hashing, virtualNodesPerNode);
    }
}

