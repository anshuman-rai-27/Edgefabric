package com.epam.edgefabric.loadbalancer.service;

import com.epam.edgefabric.consistenthashing.ConsistentHashRing;
import com.epam.edgefabric.common.dto.RegisteredCacheNodeResponse;
import com.epam.edgefabric.common.model.CacheNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HashRingNodeQueryTest {

    @Mock
    private ConsistentHashRing<CacheNode> consistentHashRing;

    @InjectMocks
    private HashRingNodeQuery hashRingNodeQuery;

    @Test
    @DisplayName("Should return mapped registered nodes")
    void shouldReturnRegisteredNodes() {
        CacheNode node1 = new CacheNode("node-1", "localhost", 8081);
        CacheNode node2 = new CacheNode("node-2", "localhost", 8082);

        when(consistentHashRing.getAllNodes()).thenReturn(List.of(node1, node2));

        List<RegisteredCacheNodeResponse> result = hashRingNodeQuery.getRegisteredNodes();

        assertEquals(2, result.size());
        assertEquals("node-1", result.get(0).getNodeId());
        assertEquals("localhost", result.get(0).getHost());
        assertEquals(8081, result.get(0).getPort());
        assertEquals("node-2", result.get(1).getNodeId());
    }

    @Test
    @DisplayName("Should return empty list when no nodes registered")
    void shouldReturnEmptyListWhenNoNodes() {
        when(consistentHashRing.getAllNodes()).thenReturn(Collections.emptyList());

        List<RegisteredCacheNodeResponse> result = hashRingNodeQuery.getRegisteredNodes();

        assertTrue(result.isEmpty());
    }
}