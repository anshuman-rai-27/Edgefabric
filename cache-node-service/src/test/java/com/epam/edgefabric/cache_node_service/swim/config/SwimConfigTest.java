package com.epam.edgefabric.cache_node_service.swim.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SwimConfigTest {

    private SwimConfig config;

    @BeforeEach
    void setUp() {
        config = new SwimConfig();
        config.setNodeId("test-node");
        config.setBindAddress("127.0.0.1");
        config.setSwimPort(7946);
        config.setHttpPort(8080);
        config.setSeedNodes(List.of("http://localhost:8081"));
        config.setProbeInterval(1000);
        config.setProbeTimeout(500);
        config.setIndirectProbeTimeout(1000);
        config.setIndirectProbes(3);
        config.setSuspicionMultiplier(4);
        config.setDeadNodeReclaimTime(30000L);
    }

    // All getters return values set by setters
    @Test
    void gettersAndSetters_shouldReturnConfiguredValues() {
        assertEquals("test-node", config.getNodeId());
        assertEquals("127.0.0.1", config.getBindAddress());
        assertEquals(7946, config.getSwimPort());
        assertEquals(8080, config.getHttpPort());
        assertEquals(List.of("http://localhost:8081"), config.getSeedNodes());
        assertEquals(1000, config.getProbeInterval());
        assertEquals(500, config.getProbeTimeout());
        assertEquals(1000, config.getIndirectProbeTimeout());
        assertEquals(3, config.getIndirectProbes());
        assertEquals(4, config.getSuspicionMultiplier());
        assertEquals(30000L, config.getDeadNodeReclaimTime());
    }

    // calculateSuspicionTimeout with cluster size 1 uses linear formula
    @Test
    void calculateSuspicionTimeout_shouldUseLinearFormulaForSingleNode() {
        long timeout = config.calculateSuspicionTimeout(1);
        assertEquals(4L * 1000, timeout);
    }

    // calculateSuspicionTimeout with cluster size > 1 uses log-based formula
    @Test
    void calculateSuspicionTimeout_shouldUseLogFormulaForMultipleNodes() {
        long timeout = config.calculateSuspicionTimeout(4);
        double expectedLogN = Math.log(4) / Math.log(2);
        long expected = (long) (4 * expectedLogN * 1000);
        assertEquals(expected, timeout);
    }

    // calculateSuspicionTimeout scales with cluster size
    @Test
    void calculateSuspicionTimeout_shouldScaleWithClusterSize() {
        long small = config.calculateSuspicionTimeout(2);
        long large = config.calculateSuspicionTimeout(16);
        assertTrue(large > small);
    }

    // toString contains key fields
    @Test
    void toString_shouldContainKeyFields() {
        String str = config.toString();
        assertTrue(str.contains("test-node"));
        assertTrue(str.contains("127.0.0.1"));
        assertTrue(str.contains("7946"));
        assertTrue(str.contains("8080"));
    }
}
