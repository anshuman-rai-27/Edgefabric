package com.epam.edgefabric.loadbalancer.rebalance.tracking;

import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.consistenthashing.ConsistentHashRing;
import com.epam.edgefabric.loadbalancer.rebalance.model.OwnershipDelta;
import com.epam.edgefabric.loadbalancer.rebalance.model.RangeOwnershipChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Set;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("DefaultRingStateTracker")
class DefaultRingStateTrackerTest {

    @Mock ConsistentHashRing<CacheNode> ring;

    private DefaultRingStateTracker tracker;

    private CacheNode nodeA;
    private CacheNode nodeB;
    private CacheNode nodeC;

    @BeforeEach
    void setUp() {
        tracker = new DefaultRingStateTracker(ring, 3);
        nodeA = new CacheNode("node-a", "host-a", 8081);
        nodeB = new CacheNode("node-b", "host-b", 8082);
        nodeC = new CacheNode("node-c", "host-c", 8083);
    }

    // ─── captureBeforeSnapshot ────────────────────────────────────────────────

    @Test
    @DisplayName("captureBeforeSnapshot stores current ring snapshot")
    void captureBeforeSnapshot_storesSnapshot() {
        TreeMap<Long, CacheNode> snap = new TreeMap<>();
        snap.put(100L, nodeA);
        snap.put(200L, nodeB);
        when(ring.getRingSnapshot()).thenReturn(snap);

        tracker.captureBeforeSnapshot();

        // After capturing, computeDelta should use the snapshot
        when(ring.getRingSnapshot()).thenReturn(snap);
        OwnershipDelta delta = tracker.computeDelta();
        assertThat(delta).isNotNull();
    }

    // ─── computeDelta with no snapshot ────────────────────────────────────────

    @Test
    @DisplayName("computeDelta returns empty delta when no before-snapshot captured")
    void computeDelta_noSnapshot_returnsEmpty() {
        OwnershipDelta delta = tracker.computeDelta();
        assertThat(delta.isEmpty()).isTrue();
    }

    @Test
    @DisplayName("computeDelta with empty set of unavailableNodeIds returns empty when no snapshot")
    void computeDelta_emptyUnavailable_noSnapshot_returnsEmpty() {
        OwnershipDelta delta = tracker.computeDelta(Set.of("node-dead"));
        assertThat(delta.isEmpty()).isTrue();
    }

    // ─── computeDelta: empty after-snapshot ───────────────────────────────────

    @Test
    @DisplayName("computeDelta returns empty delta when after-snapshot (ring) is empty")
    void computeDelta_emptyAfterRing_returnsEmpty() {
        TreeMap<Long, CacheNode> before = new TreeMap<>();
        before.put(100L, nodeA);
        when(ring.getRingSnapshot()).thenReturn(before);
        tracker.captureBeforeSnapshot();

        when(ring.getRingSnapshot()).thenReturn(new TreeMap<>());
        OwnershipDelta delta = tracker.computeDelta();
        assertThat(delta.isEmpty()).isTrue();
    }

    // ─── computeDelta: node added (core scenario) ─────────────────────────────

    @Test
    @DisplayName("computeDelta detects new node as gaining ownership of a range")
    void computeDelta_nodeAdded_detectsNewOwner() {
        // BEFORE: only A and B on the ring (simplified, 2 vnodes each, RF=2)
        tracker = new DefaultRingStateTracker(ring, 2);
        TreeMap<Long, CacheNode> before = new TreeMap<>();
        before.put(100L, nodeA);
        before.put(300L, nodeB);
        before.put(500L, nodeA);
        before.put(700L, nodeB);
        when(ring.getRingSnapshot()).thenReturn(before);
        tracker.captureBeforeSnapshot();

        // AFTER: C joins at position 200 and 600
        TreeMap<Long, CacheNode> after = new TreeMap<>();
        after.put(100L, nodeA);
        after.put(200L, nodeC);  // new
        after.put(300L, nodeB);
        after.put(500L, nodeA);
        after.put(600L, nodeC);  // new
        after.put(700L, nodeB);
        when(ring.getRingSnapshot()).thenReturn(after);

        OwnershipDelta delta = tracker.computeDelta(Set.of());

        assertThat(delta.isEmpty()).isFalse();
        assertThat(delta.changes()).allMatch(c -> c.gainingNode().getNodeId().equals("node-c"));
    }

    @Test
    @DisplayName("computeDelta produces no changes when ring is unchanged")
    void computeDelta_unchangedRing_empty() {
        TreeMap<Long, CacheNode> snap = new TreeMap<>();
        snap.put(100L, nodeA);
        snap.put(200L, nodeB);
        snap.put(300L, nodeA);
        snap.put(400L, nodeB);
        when(ring.getRingSnapshot()).thenReturn(snap);
        tracker.captureBeforeSnapshot();

        when(ring.getRingSnapshot()).thenReturn(snap);
        OwnershipDelta delta = tracker.computeDelta();

        assertThat(delta.isEmpty()).isTrue();
    }

    // ─── computeDelta: unavailable node filtering ─────────────────────────────

    @Test
    @DisplayName("computeDelta excludes unavailable nodes as data source")
    void computeDelta_unavailableNodeExcluded_sourceIsAvailableNode() {
        tracker = new DefaultRingStateTracker(ring, 2);
        TreeMap<Long, CacheNode> before = new TreeMap<>();
        before.put(100L, nodeA);
        before.put(300L, nodeB);
        when(ring.getRingSnapshot()).thenReturn(before);
        tracker.captureBeforeSnapshot();

        TreeMap<Long, CacheNode> after = new TreeMap<>();
        after.put(100L, nodeA);
        after.put(200L, nodeC); // new
        after.put(300L, nodeB);
        when(ring.getRingSnapshot()).thenReturn(after);

        // nodeA is unavailable — source must be nodeB
        OwnershipDelta delta = tracker.computeDelta(Set.of("node-a"));

        assertThat(delta.changes()).extracting(RangeOwnershipChange::losingNode)
                .isNotEmpty()
                .allMatch(n -> !n.getNodeId().equals("node-a"));
    }

    // ─── clearSnapshot ────────────────────────────────────────────────────────

    @Test
    @DisplayName("clearSnapshot makes computeDelta return empty again")
    void clearSnapshot_resetsState() {
        TreeMap<Long, CacheNode> snap = new TreeMap<>();
        snap.put(100L, nodeA);
        when(ring.getRingSnapshot()).thenReturn(snap);
        tracker.captureBeforeSnapshot();

        tracker.clearSnapshot();

        OwnershipDelta delta = tracker.computeDelta();
        assertThat(delta.isEmpty()).isTrue();
    }

    // ─── computeDelta no-arg delegates to computeDelta(empty set) ────────────

    @Test
    @DisplayName("computeDelta() with no args delegates to version with empty unavailableIds")
    void computeDelta_noArgs_delegatesToFull() {
        TreeMap<Long, CacheNode> before = new TreeMap<>();
        before.put(100L, nodeA);
        before.put(200L, nodeB);
        when(ring.getRingSnapshot()).thenReturn(before);
        tracker.captureBeforeSnapshot();

        TreeMap<Long, CacheNode> after = new TreeMap<>();
        after.put(100L, nodeA);
        after.put(200L, nodeB);
        when(ring.getRingSnapshot()).thenReturn(after);

        OwnershipDelta noArgs = tracker.computeDelta();
        OwnershipDelta withEmpty = tracker.computeDelta(Set.of());

        assertThat(noArgs.isEmpty()).isEqualTo(withEmpty.isEmpty());
    }

    // ─── wrap-around (first vnode uses last as previousPos) ───────────────────

    @Test
    @DisplayName("computeDelta handles wrap-around ring correctly")
    void computeDelta_wrapAround_rangeStartIsLastVnodePos() {
        tracker = new DefaultRingStateTracker(ring, 1);
        TreeMap<Long, CacheNode> before = new TreeMap<>();
        before.put(1000L, nodeA);
        before.put(3000L, nodeB);
        when(ring.getRingSnapshot()).thenReturn(before);
        tracker.captureBeforeSnapshot();

        TreeMap<Long, CacheNode> after = new TreeMap<>();
        after.put(500L, nodeC);   // inserted BEFORE first position (wrap-around range)
        after.put(1000L, nodeA);
        after.put(3000L, nodeB);
        when(ring.getRingSnapshot()).thenReturn(after);

        OwnershipDelta delta = tracker.computeDelta(Set.of());

        // C gains the wrap-around range (3000, 500] — i.e. rangeStart=3000, rangeEnd=500
        assertThat(delta.changes()).anySatisfy(c -> {
            assertThat(c.gainingNode().getNodeId()).isEqualTo("node-c");
            assertThat(c.rangeStart()).isEqualTo(3000L);
            assertThat(c.rangeEnd()).isEqualTo(500L);
        });
    }
}

