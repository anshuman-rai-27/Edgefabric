package com.epam.edgefabric.loadbalancer.config;

import com.epam.edgefabric.consistenthashing.ConsistentHashRing;
import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.loadbalancer.strategy.ConsistentHashStrategy;
import com.epam.edgefabric.loadbalancer.strategy.NodeSelectionStrategy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Slf4j
@Configuration
public class SelectionStrategyConfig {

    @Bean
    public NodeSelectionStrategy nodeSelectionStrategy(
            ConsistentHashRing<CacheNode> consistentHashRing,
            @Value("${consistent.hash.replication-factor}") int replicationFactor) {

        log.info("Creating ConsistentHashStrategy with replicationFactor: {}", replicationFactor);

        return new ConsistentHashStrategy(consistentHashRing, replicationFactor);
    }
}