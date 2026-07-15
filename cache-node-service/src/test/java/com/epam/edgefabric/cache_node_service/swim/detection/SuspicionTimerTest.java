package com.epam.edgefabric.cache_node_service.swim.detection;

import com.epam.edgefabric.cache_node_service.swim.config.SwimConfig;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SuspicionTimerTest {

    @Mock
    private SwimConfig config;

    private SuspicionTimer suspicionTimer;

    @BeforeEach
    void setUp() {
        suspicionTimer = new SuspicionTimer(config);
        // Default: 200ms timeout so tests don't have to wait long
        lenient().when(config.calculateSuspicionTimeout(anyInt())).thenReturn(200L);
    }

    @Test
    void startTimer_shouldAddTimerForNode() {
        suspicionTimer.startTimer("node-1", 5);

        assertTrue(suspicionTimer.hasTimer("node-1"));
        assertEquals(1, suspicionTimer.activeTimerCount());
    }

    @Test
    void startTimer_shouldBeIdempotent_whenCalledTwiceForSameNode() {
        suspicionTimer.startTimer("node-1", 5);
        suspicionTimer.startTimer("node-1", 5); // second call must be ignored

        assertEquals(1, suspicionTimer.activeTimerCount());
        // calculateSuspicionTimeout should only have been called once (computeIfAbsent)
        verify(config, times(1)).calculateSuspicionTimeout(5);
    }

    @Test
    void startTimer_shouldCallCalculateSuspicionTimeout_withGivenClusterSize() {
        suspicionTimer.startTimer("node-2", 10);

        verify(config).calculateSuspicionTimeout(10);
    }

    @Test
    void startTimer_shouldTrackMultipleNodesIndependently() {
        suspicionTimer.startTimer("node-A", 5);
        suspicionTimer.startTimer("node-B", 5);

        assertTrue(suspicionTimer.hasTimer("node-A"));
        assertTrue(suspicionTimer.hasTimer("node-B"));
        assertEquals(2, suspicionTimer.activeTimerCount());
    }

    @Test
    void cancelTimer_shouldRemoveExistingTimer() {
        suspicionTimer.startTimer("node-1", 5);
        suspicionTimer.cancelTimer("node-1");

        assertFalse(suspicionTimer.hasTimer("node-1"));
        assertEquals(0, suspicionTimer.activeTimerCount());
    }

    @Test
    void cancelTimer_shouldBeNoOp_whenNodeHasNoTimer() {
        // should not throw
        assertDoesNotThrow(() -> suspicionTimer.cancelTimer("ghost-node"));
        assertEquals(0, suspicionTimer.activeTimerCount());
    }

    @Test
    void cancelTimer_shouldOnlyRemoveTargetNode_notOthers() {
        suspicionTimer.startTimer("node-A", 5);
        suspicionTimer.startTimer("node-B", 5);

        suspicionTimer.cancelTimer("node-A");

        assertFalse(suspicionTimer.hasTimer("node-A"));
        assertTrue(suspicionTimer.hasTimer("node-B"));
        assertEquals(1, suspicionTimer.activeTimerCount());
    }

    @Test
    void checkExpiredTimers_shouldReturnEmptyList_whenNoTimers() {
        List<String> expired = suspicionTimer.checkExpiredTimers();

        assertTrue(expired.isEmpty());
    }

    @Test
    void checkExpiredTimers_shouldReturnEmptyList_whenTimerNotYetExpired() {

        when(config.calculateSuspicionTimeout(anyInt())).thenReturn(60_000L);
        suspicionTimer.startTimer("node-1", 5);

        List<String> expired = suspicionTimer.checkExpiredTimers();

        assertTrue(expired.isEmpty());
        // Timer still present because it has not expired
        assertTrue(suspicionTimer.hasTimer("node-1"));
    }

    @Test
    void checkExpiredTimers_shouldReturnAndRemoveExpiredNode() {
        // Very short timeout so it expires quickly
        when(config.calculateSuspicionTimeout(anyInt())).thenReturn(1L);
        suspicionTimer.startTimer("node-1", 5);

        // Wait until the timer physically expires — no arbitrary sleep
        Awaitility.await()
                .atMost(Duration.ofMillis(500))
                .pollInterval(Duration.ofMillis(5))
                .until(() -> suspicionTimer.getRemainingMs("node-1") == 0);

        List<String> expired = suspicionTimer.checkExpiredTimers();

        assertEquals(1, expired.size());
        assertEquals("node-1", expired.getFirst());
        // Timer must be removed after expiry
        assertFalse(suspicionTimer.hasTimer("node-1"));
        assertEquals(0, suspicionTimer.activeTimerCount());
    }

    @Test
    void checkExpiredTimers_shouldOnlyReturnExpiredNodes_notActive() {
        when(config.calculateSuspicionTimeout(1)).thenReturn(1L);       // expires fast
        when(config.calculateSuspicionTimeout(5)).thenReturn(60_000L);  // stays active

        suspicionTimer.startTimer("dying-node", 1);
        suspicionTimer.startTimer("healthy-node", 5);

        // Wait only for the fast timer to expire — healthy-node remains untouched
        Awaitility.await()
                .atMost(Duration.ofMillis(500))
                .pollInterval(Duration.ofMillis(5))
                .until(() -> suspicionTimer.getRemainingMs("dying-node") == 0);

        List<String> expired = suspicionTimer.checkExpiredTimers();

        assertEquals(1, expired.size());
        assertEquals("dying-node", expired.getFirst());
        assertFalse(suspicionTimer.hasTimer("dying-node"));
        assertTrue(suspicionTimer.hasTimer("healthy-node"));
    }

    @Test
    void checkExpiredTimers_shouldReturnMultipleExpiredNodes() {
        when(config.calculateSuspicionTimeout(anyInt())).thenReturn(1L);
        suspicionTimer.startTimer("node-A", 3);
        suspicionTimer.startTimer("node-B", 3);
        suspicionTimer.startTimer("node-C", 3);

        // Wait until all three timers have expired
        Awaitility.await()
                .atMost(Duration.ofMillis(500))
                .pollInterval(Duration.ofMillis(5))
                .until(() -> suspicionTimer.getRemainingMs("node-A") == 0
                        && suspicionTimer.getRemainingMs("node-B") == 0
                        && suspicionTimer.getRemainingMs("node-C") == 0);

        List<String> expired = suspicionTimer.checkExpiredTimers();

        assertEquals(3, expired.size());
        assertTrue(expired.containsAll(List.of("node-A", "node-B", "node-C")));
        assertEquals(0, suspicionTimer.activeTimerCount());
    }

    @Test
    void hasTimer_shouldReturnFalse_forUnknownNode() {
        assertFalse(suspicionTimer.hasTimer("unknown"));
    }

    @Test
    void hasTimer_shouldReturnTrue_afterTimerStarted() {
        suspicionTimer.startTimer("node-1", 5);

        assertTrue(suspicionTimer.hasTimer("node-1"));
    }

    @Test
    void hasTimer_shouldReturnFalse_afterTimerCancelled() {
        suspicionTimer.startTimer("node-1", 5);
        suspicionTimer.cancelTimer("node-1");

        assertFalse(suspicionTimer.hasTimer("node-1"));
    }

    @Test
    void activeTimerCount_shouldReturnZero_initially() {
        assertEquals(0, suspicionTimer.activeTimerCount());
    }

    @Test
    void activeTimerCount_shouldIncrementOnStart_andDecrementOnCancel() {
        suspicionTimer.startTimer("node-1", 5);
        assertEquals(1, suspicionTimer.activeTimerCount());

        suspicionTimer.startTimer("node-2", 5);
        assertEquals(2, suspicionTimer.activeTimerCount());

        suspicionTimer.cancelTimer("node-1");
        assertEquals(1, suspicionTimer.activeTimerCount());
    }

    @Test
    void getRemainingMs_shouldReturnMinusOne_forUnknownNode() {
        assertEquals(-1, suspicionTimer.getRemainingMs("ghost"));
    }

    @Test
    void getRemainingMs_shouldReturnPositiveValue_forActiveTimer() {
        when(config.calculateSuspicionTimeout(anyInt())).thenReturn(60_000L);
        suspicionTimer.startTimer("node-1", 5);

        long remaining = suspicionTimer.getRemainingMs("node-1");

        assertTrue(remaining > 0, "Expected positive remaining time but got: " + remaining);
        assertTrue(remaining <= 60_000L);
    }

    @Test
    void getRemainingMs_shouldReturnZero_forExpiredTimer() {
        when(config.calculateSuspicionTimeout(anyInt())).thenReturn(1L);
        suspicionTimer.startTimer("node-1", 5);

        // Poll until remainingMs() itself reports 0 — no arbitrary sleep needed
        Awaitility.await()
                .atMost(Duration.ofMillis(500))
                .pollInterval(Duration.ofMillis(5))
                .until(() -> suspicionTimer.getRemainingMs("node-1") == 0);

        // Confirm the clamped value is exactly 0
        assertEquals(0, suspicionTimer.getRemainingMs("node-1"));
    }

    @Test
    void cancelAll_shouldClearAllTimers() {
        suspicionTimer.startTimer("node-A", 5);
        suspicionTimer.startTimer("node-B", 5);
        suspicionTimer.startTimer("node-C", 5);

        suspicionTimer.cancelAll();

        assertEquals(0, suspicionTimer.activeTimerCount());
        assertFalse(suspicionTimer.hasTimer("node-A"));
        assertFalse(suspicionTimer.hasTimer("node-B"));
        assertFalse(suspicionTimer.hasTimer("node-C"));
    }

    @Test
    void cancelAll_shouldBeNoOp_whenNoTimersPresent() {
        assertDoesNotThrow(() -> suspicionTimer.cancelAll());
        assertEquals(0, suspicionTimer.activeTimerCount());
    }
}

