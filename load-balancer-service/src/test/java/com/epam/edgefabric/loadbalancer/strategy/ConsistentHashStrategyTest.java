package com.epam.edgefabric.loadbalancer.strategy;

import com.epam.edgefabric.consistenthashing.ConsistentHashRing;
import com.epam.edgefabric.common.model.CacheNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("ConsistentHashStrategy Tests")
class ConsistentHashStrategyTest {

    @Mock
    private ConsistentHashRing<CacheNode> hashRing;

    private ConsistentHashStrategy strategy;

    @BeforeEach
    void setUp() {
        strategy = new ConsistentHashStrategy(hashRing, 3);
    }

    @Test
    void selectNodes_shouldReturnNodeList() {
        String key = "test-key";
        CacheNode expectedNode = new CacheNode("node1", "localhost", 8080);
        when(hashRing.getNodes(key, 3)).thenReturn(List.of(expectedNode));

        List<CacheNode> result = strategy.selectNodes(key);

        assertEquals(1, result.size());
        assertEquals(expectedNode, result.get(0));
        verify(hashRing).getNodes(key, 3);
    }

    @Test
    void selectNodes_shouldReturnEmptyListWhenNoNodes() {
        String key = "test-key";
        when(hashRing.getNodes(key, 3)).thenReturn(Collections.emptyList());

        List<CacheNode> result = strategy.selectNodes(key);

        assertEquals(0, result.size());
    }
}