package com.epam.edgefabric.loadbalancer.model;

import com.epam.edgefabric.common.model.CacheNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("CacheNode Model Tests")
class CacheNodeTest {

    @Nested
    @DisplayName("equals() method tests")
    class EqualsTests {

        @Test
        @DisplayName("Different type should not be equal")
        void differentType_shouldNotBeEqual() {
            CacheNode node = new CacheNode("node1", "localhost", 8080);
            assertNotEquals("not a CacheNode", node);
        }

        @Test
        @DisplayName("Same object should be equal (reflexive)")
        void sameObject_shouldBeEqual() {
            CacheNode node = new CacheNode("node1", "localhost", 8080);
            assertEquals(node, node);
        }

        @Test
        @DisplayName("Null comparison should return false")
        void nullComparison_shouldReturnFalse() {
            CacheNode node = new CacheNode("node1", "localhost", 8080);
            assertNotEquals(null, node);
        }

        @Test
        @DisplayName("Same nodeId should be equal")
        void sameNodeId_shouldBeEqual() {
            CacheNode node1 = new CacheNode("node1", "localhost", 8080);
            CacheNode node2 = new CacheNode("node1", "differentHost", 9090);
            assertEquals(node1, node2);
        }

        @Test
        @DisplayName("Different nodeId should not be equal")
        void differentNodeId_shouldNotBeEqual() {
            CacheNode node1 = new CacheNode("node1", "localhost", 8080);
            CacheNode node2 = new CacheNode("node2", "localhost", 8080);
            assertNotEquals(node1, node2);
        }

        @Test
        @DisplayName("Symmetric equality")
        void symmetricEquality() {
            CacheNode node1 = new CacheNode("node1", "host1", 8080);
            CacheNode node2 = new CacheNode("node1", "host2", 9090);
            assertEquals(node1, node2);
            assertEquals(node2, node1);
        }

        @Test
        @DisplayName("Transitive equality")
        void transitiveEquality() {
            CacheNode node1 = new CacheNode("node1", "host1", 8080);
            CacheNode node2 = new CacheNode("node1", "host2", 9090);
            CacheNode node3 = new CacheNode("node1", "host3", 7070);
            assertEquals(node1, node2);
            assertEquals(node2, node3);
            assertEquals(node1, node3);
        }
    }

    @Nested
    @DisplayName("hashCode() method tests")
    class HashCodeTests {

        @Test
        @DisplayName("Same nodeId should produce same hashCode")
        void sameNodeId_shouldProduceSameHashCode() {
            CacheNode node1 = new CacheNode("node1", "localhost", 8080);
            CacheNode node2 = new CacheNode("node1", "differentHost", 9090);
            assertEquals(node1.hashCode(), node2.hashCode());
        }

        @Test
        @DisplayName("Different nodeId should produce different hashCode")
        void differentNodeId_shouldProduceDifferentHashCode() {
            CacheNode node1 = new CacheNode("node1", "localhost", 8080);
            CacheNode node2 = new CacheNode("node2", "localhost", 8080);
            assertNotEquals(node1.hashCode(), node2.hashCode());
        }

        @Test
        @DisplayName("hashCode should be consistent")
        void hashCode_shouldBeConsistent() {
            CacheNode node = new CacheNode("node1", "localhost", 8080);
            int hashCode1 = node.hashCode();
            int hashCode2 = node.hashCode();
            assertEquals(hashCode1, hashCode2);
        }

        @Test
        @DisplayName("Equal objects must have equal hashCodes")
        void equalObjects_mustHaveEqualHashCodes() {
            CacheNode node1 = new CacheNode("node1", "host1", 8080);
            CacheNode node2 = new CacheNode("node1", "host2", 9090);
            assertEquals(node1, node2);
            assertEquals(node1.hashCode(), node2.hashCode());
        }
    }



    @Nested
    @DisplayName("Other method tests")
    class OtherMethodTests {

        @Test
        @DisplayName("getNodeIdentifier should return correct format")
        void getNodeIdentifier_shouldReturnCorrectFormat() {
            CacheNode node = new CacheNode("node1", "localhost", 8080);
            assertEquals("node1:localhost:8080", node.getHashRingIdentifier());
        }

        @Test
        @DisplayName("getBaseUrl should return correct URL format")
        void getBaseUrl_shouldReturnCorrectFormat() {
            CacheNode node = new CacheNode("node1", "localhost", 8080);
            assertEquals("http://localhost:8080", node.getBaseUrl());
        }

        @Test
        @DisplayName("Getters should return correct values")
        void getters_shouldReturnCorrectValues() {
            CacheNode node = new CacheNode("node1", "localhost", 8080);
            assertEquals("node1", node.getNodeId());
            assertEquals("localhost", node.getHost());
            assertEquals(8080, node.getPort());
        }
    }
}