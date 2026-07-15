package com.epam.edgefabric.cache_node_service.swim.gossip;

import com.epam.edgefabric.cache_node_service.swim.model.MemberState;
import com.epam.edgefabric.cache_node_service.swim.model.MemberUpdate;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PiggybackQueueTest {

    // Verifies enqueue, replacement, transmit accounting, and expiry logic.
    @Test
    void getUpdatesForMessage_shouldTransmitAndEventuallyExpireEntries() {
        PiggybackQueue queue = new PiggybackQueue();

        queue.enqueue(new MemberUpdate("node-1", "10.0.0.1", 7946, 8080, MemberState.ALIVE, 1));
        queue.enqueue(new MemberUpdate("node-2", "10.0.0.2", 7947, 8081, MemberState.SUSPECT, 2));
        queue.enqueue(new MemberUpdate("node-1", "10.0.0.1", 7946, 8080, MemberState.DEAD, 3));

        assertEquals(2, queue.size());

        List<MemberUpdate> round1 = queue.getUpdatesForMessage(10, 1);
        List<MemberUpdate> round2 = queue.getUpdatesForMessage(10, 1);
        List<MemberUpdate> round3 = queue.getUpdatesForMessage(10, 1);

        assertEquals(2, round1.size());
        assertEquals(2, round2.size());
        assertEquals(2, round3.size());
        assertTrue(queue.isEmpty());
        assertTrue(round1.stream().anyMatch(update -> "node-1".equals(update.getNodeId()) && update.getState() == MemberState.DEAD));
    }

    // Verifies null-safe enqueue behavior and empty queue reads.
    @Test
    void enqueue_shouldIgnoreInvalidInputs() {
        PiggybackQueue queue = new PiggybackQueue();

        queue.enqueue(null);
        queue.enqueue(new MemberUpdate(null, "10.0.0.1", 7946, 8080, MemberState.ALIVE, 1));

        assertTrue(queue.isEmpty());
        assertTrue(queue.getUpdatesForMessage(3, 4).isEmpty());
    }

    // Verifies remove and clear utilities update queue state.
    @Test
    void removeAndClear_shouldUpdateSizeAndEmptiness() {
        PiggybackQueue queue = new PiggybackQueue();

        queue.enqueue(new MemberUpdate("node-1", "10.0.0.1", 7946, 8080, MemberState.ALIVE, 1));
        queue.enqueue(new MemberUpdate("node-2", "10.0.0.2", 7947, 8081, MemberState.ALIVE, 1));
        queue.remove("node-1");

        assertEquals(1, queue.size());
        assertFalse(queue.isEmpty());

        queue.clear();

        assertEquals(0, queue.size());
        assertTrue(queue.isEmpty());
    }

    // Verifies static sizing formulas across min, middle, and max bounds.
    @Test
    void staticSizingMethods_shouldRespectExpectedBounds() {
        assertEquals(3, PiggybackQueue.calculateMaxTransmits(1));
        assertEquals(9, PiggybackQueue.calculateMaxTransmits(4));

        assertEquals(4, PiggybackQueue.maxEntriesPerMessage(1));
        assertEquals(10, PiggybackQueue.maxEntriesPerMessage(200));

        int mid = PiggybackQueue.maxEntriesPerMessage(7);
        assertTrue(mid >= 4 && mid <= 10);
    }

    // Verifies getUpdatesForMessage respects maxItems limit.
    @Test
    void getUpdatesForMessage_shouldRespectMaxItemsLimit() {
        PiggybackQueue queue = new PiggybackQueue();

        for (int i = 0; i < 5; i++) {
            queue.enqueue(new MemberUpdate("node-" + i, "10.0.0." + i, 7946 + i, 8080 + i, MemberState.ALIVE, 1));
        }

        List<MemberUpdate> limited = queue.getUpdatesForMessage(2, 5);
        assertEquals(2, limited.size());
    }

    // Verifies entries are sorted by transmit count (least transmitted first).
    @Test
    void getUpdatesForMessage_shouldPrioritizeLeastTransmitted() {
        PiggybackQueue queue = new PiggybackQueue();
        queue.enqueue(new MemberUpdate("old-node", "10.0.0.1", 7946, 8080, MemberState.ALIVE, 1));
        queue.getUpdatesForMessage(1, 10);
        queue.getUpdatesForMessage(1, 10);

        queue.enqueue(new MemberUpdate("new-node", "10.0.0.2", 7947, 8081, MemberState.ALIVE, 1));

        List<MemberUpdate> result = queue.getUpdatesForMessage(1, 10);
        assertEquals("new-node", result.get(0).getNodeId());
    }

    // Verifies calculateMaxTransmits for various cluster sizes.
    @Test
    void calculateMaxTransmits_shouldScaleLogarithmically() {
        assertTrue(PiggybackQueue.calculateMaxTransmits(0) >= 3);
        assertTrue(PiggybackQueue.calculateMaxTransmits(2) > PiggybackQueue.calculateMaxTransmits(1));
        assertTrue(PiggybackQueue.calculateMaxTransmits(100) > PiggybackQueue.calculateMaxTransmits(10));
    }

    // Verifies maxEntriesPerMessage boundary clamp at small cluster.
    @Test
    void maxEntriesPerMessage_shouldClampAtMinimum() {
        assertEquals(4, PiggybackQueue.maxEntriesPerMessage(0));
        assertEquals(4, PiggybackQueue.maxEntriesPerMessage(2));
    }
}

