package com.epam.edgefabric.cache_node_service.config;

import com.epam.edgefabric.hashing.Hashing;
import com.epam.edgefabric.hashing.HashingAlgorithm;
import com.epam.edgefabric.hashing.HashingProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Provides the same MurmurHash3 hashing bean used by the load balancer's consistent hash ring.
 * Required by the rebalance internal controller to determine which keys fall in a given hash range.
 */
@Configuration
public class HashingConfig {

    @Bean
    public Hashing hashing() {
        return HashingProvider.getInstance(HashingAlgorithm.MURMUR3);
    }
}

