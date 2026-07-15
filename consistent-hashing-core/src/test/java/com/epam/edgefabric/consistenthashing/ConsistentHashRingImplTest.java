package com.epam.edgefabric.consistenthashing;

import com.epam.edgefabric.hashing.HashingAlgorithm;
import com.epam.edgefabric.hashing.HashingProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ConsistentHashRingImplTest {

    private ConsistentHashRing<TestNode> ring;
    private static final int VIRTUAL_NODES = 100;

    @BeforeEach
    void setUp() {
        ring = new ConsistentHashRingImpl<>(
                HashingProvider.getInstance(HashingAlgorithm.MURMUR3), VIRTUAL_NODES);
    }

    @Test
    void addSingleNodeSetsCountToOne() {
        ring.addNode(node("n1"));
        assertThat(ring.getNodeCount()).isEqualTo(1);
        assertThat(ring.isEmpty()).isFalse();
    }

    @Test
    void addDuplicateNodeIsIgnored() {
        ring.addNode(node("n1"));
        ring.addNode(node("n1"));
        assertThat(ring.getNodeCount()).isEqualTo(1);
    }

    @Test
    void addMultipleNodesCountsAll() {
        addNodes("n1", "n2", "n3");
        assertThat(ring.getNodeCount()).isEqualTo(3);
    }


    @Test
    void removeExistingNodeRemovesIt() {
        TestNode node = node("n1");
        ring.addNode(node);
        ring.removeNode(node);
        assertThat(ring.isEmpty()).isTrue();
    }

    @Test
    void removeNodeByIdRemovesIt() {
        ring.addNode(node("n1"));
        ring.removeNode("n1");
        assertThat(ring.getNodeCount()).isZero();
    }

    @Test
    void removeNonExistentNodeNoChange() {
        ring.addNode(node("n1"));
        ring.removeNode("non-existent");
        assertThat(ring.getNodeCount()).isEqualTo(1);
    }


    @Test
    void newRingIsEmpty() {
        assertThat(ring.isEmpty()).isTrue();
    }

    @Test
    void getNodeOnEmptyRingReturnsNull() {
        assertThat(ring.getNode("any-key")).isNull();
    }

    @Test
    void getNodeWithSingleNodeAlwaysReturnsThatNode() {
        TestNode node = node("n1");
        ring.addNode(node);
        assertThat(ring.getNode("key-1")).isEqualTo(node);
        assertThat(ring.getNode("key-2")).isEqualTo(node);
        assertThat(ring.getNode("key-xyz")).isEqualTo(node);
    }

    @Test
    void getNodeSameKeyReturnsConsistentResult() {
        addNodes("n1", "n2", "n3");
        TestNode first = ring.getNode("my-key");
        for (int i = 0; i < 100; i++) {
            assertThat(ring.getNode("my-key")).isEqualTo(first);
        }
    }


    @Test
    void getAllNodesReturnsDistinctPhysicalNodes() {
        addNodes("n1", "n2");
        assertThat(ring.getAllNodes()).hasSize(2);
    }

    @Test
    void getAllNodesOnEmptyRingReturnsEmptyList() {
        assertThat(ring.getAllNodes()).isEmpty();
    }


    @Test
    void getNodesReturnsRequestedCount() {
        addNodes("n1", "n2", "n3");
        List<TestNode> nodes = ring.getNodes("key", 2);
        assertThat(nodes).hasSize(2);
        assertThat(nodes.stream().map(TestNode::getNodeId).distinct()).hasSize(2);
    }

    @Test
    void getNodesWhenCountExceedsAvailableReturnsAll() {
        addNodes("n1", "n2");
        assertThat(ring.getNodes("key", 5)).hasSize(2);
    }

    @Test
    void getNodesReturnsAllDistinctNodes() {
        addNodes("n1", "n2", "n3");
        List<TestNode> nodes = ring.getNodes("key", 3);
        assertThat(nodes.stream().map(TestNode::getNodeId).distinct()).hasSize(3);
    }

    @Test
    void getAllNodeIdsReturnsAllRegisteredIds() {
        addNodes("n1", "n2");
        assertThat(ring.getAllNodeIds()).containsExactlyInAnyOrder("n1", "n2");
    }

    @Test
    void getAllNodeIdsOnEmptyRingReturnsEmptySet() {
        assertThat(ring.getAllNodeIds()).isEmpty();
    }

    @Test
    void getNodeCountTracksAddAndRemove() {
        assertThat(ring.getNodeCount()).isZero();
        ring.addNode(node("n1"));
        assertThat(ring.getNodeCount()).isEqualTo(1);
        ring.addNode(node("n2"));
        assertThat(ring.getNodeCount()).isEqualTo(2);
        ring.removeNode("n1");
        assertThat(ring.getNodeCount()).isEqualTo(1);
    }

    private void addNodes(String... ids) {
        for (String id : ids) {
            ring.addNode(node(id));
        }
    }

    private TestNode node(String id) {
        return new TestNode(id);
    }

    static class TestNode implements Node {
        private final String nodeId;

        TestNode(String nodeId) {
            this.nodeId = nodeId;
        }

        @Override
        public String getNodeId() {
            return nodeId;
        }

        @Override
        public String getHashRingIdentifier() {
            return "host-" + nodeId + ":8080";
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof TestNode that)) return false;
            return nodeId.equals(that.nodeId);
        }

        @Override
        public int hashCode() {
            return nodeId.hashCode();
        }
    }
}