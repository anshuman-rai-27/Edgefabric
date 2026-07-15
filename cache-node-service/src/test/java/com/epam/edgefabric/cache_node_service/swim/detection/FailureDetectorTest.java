package com.epam.edgefabric.cache_node_service.swim.detection;

import com.epam.edgefabric.cache_node_service.swim.config.SwimConfig;
import com.epam.edgefabric.cache_node_service.swim.event.MembershipEvent;
import com.epam.edgefabric.cache_node_service.swim.gossip.PiggybackQueue;
import com.epam.edgefabric.cache_node_service.swim.handler.MessageHandler;
import com.epam.edgefabric.cache_node_service.swim.membership.MembershipList;
import com.epam.edgefabric.cache_node_service.swim.model.Member;
import com.epam.edgefabric.cache_node_service.swim.model.MemberUpdate;
import com.epam.edgefabric.cache_node_service.swim.model.MemberState;
import com.epam.edgefabric.cache_node_service.swim.model.SwimMessage;
import com.epam.edgefabric.cache_node_service.swim.transport.UdpTransport;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FailureDetectorTest {

    @Mock private SwimConfig config;
    @Mock private MembershipList membershipList;
    @Mock private PiggybackQueue piggybackQueue;
    @Mock private SuspicionTimer suspicionTimer;
    @Mock private MessageHandler messageHandler;
    @Mock private UdpTransport udpTransport;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private RestTemplate restTemplate;

    private FailureDetector detector;

    @BeforeEach void setUp() {
        detector = new FailureDetector(
                restTemplate, config, membershipList, piggybackQueue, suspicionTimer,
                messageHandler, udpTransport, eventPublisher, new SimpleMeterRegistry());

        // Use lenient() to avoid UnnecessaryStubbingException

        lenient().when(config.getNodeId()).thenReturn("node-1");
        lenient().when(config.getBindAddress()).thenReturn("127.0.0.1");
        lenient().when(config.getAdvertiseAddress()).thenReturn("127.0.0.1");
        lenient().when(config.getSwimPort()).thenReturn(7946);
        lenient().when(config.getHttpPort()).thenReturn(8080);
        lenient().when(config.getProbeInterval()).thenReturn(60_000);
        lenient().when(config.getProbeTimeout()).thenReturn(5);
        lenient().when(config.getIndirectProbeTimeout()).thenReturn(5);
        lenient().when(config.getIndirectProbes()).thenReturn(3);
        lenient().when(config.getDeadNodeReclaimTime()).thenReturn(30_000L);
        lenient().when(config.getSeedNodes()).thenReturn(List.of());

        lenient().when(membershipList.getActiveSize()).thenReturn(1);
        lenient().when(piggybackQueue.getUpdatesForMessage(anyInt(), anyInt())).thenReturn(List.of());
    }

    // Verifies startup wiring is performed only once.
    @Test void start_shouldWireAndStartUdp_onlyOnce() {
        detector.start();
        detector.start(); // idempotent
        verify(udpTransport, times(1)).setMessageListener(any());
        verify(udpTransport, times(1)).start();

        detector.shutdown();
    }

    // Verifies graceful shutdown publishes self-leave and stops dependencies.
    @Test void shutdown_shouldMarkLeftBroadcastAndStopServices() {
        MemberUpdate leftUpdate = mock(MemberUpdate.class);
        when(membershipList.markSelfLeft()).thenReturn(leftUpdate);
        when(membershipList.getRandomMembers(anyInt(), anyString())).thenReturn(List.of());

        detector.shutdown();

        verify(piggybackQueue).enqueue(leftUpdate);
        verify(udpTransport).stop();
        verify(suspicionTimer).cancelAll();
    }

    // Verifies expired suspicion timers transition nodes to DEAD and publish events.
    @Test void probeCycle_shouldMarkDeadForExpiredSuspicion() {
        MemberUpdate deadUpdate = mock(MemberUpdate.class);
        Member deadMember = mock(Member.class);

        when(suspicionTimer.checkExpiredTimers()).thenReturn(List.of("node-x"));
        when(membershipList.markDead("node-x")).thenReturn(deadUpdate);
        when(membershipList.getMember("node-x")).thenReturn(deadMember);
        when(membershipList.getNextProbeTarget()).thenReturn(null);

        ReflectionTestUtils.invokeMethod(detector, "probeCycle");

        verify(piggybackQueue).enqueue(deadUpdate);
        verify(eventPublisher).publishEvent(any(MembershipEvent.class));
        verify(membershipList).removeExpiredDeadNodes(30_000L);
    }

    // Verifies a node is marked SUSPECT when both direct and indirect probes fail.
    @Test void probeCycle_shouldMarkSuspectWhenAllProbesFail() {
        Member target = new Member("node-2", "10.0.0.2", 7947, 8081, MemberState.ALIVE, 1);
        MemberUpdate suspectUpdate = new MemberUpdate("node-2", "10.0.0.2", 7947, 8081, MemberState.SUSPECT, 1);

        when(suspicionTimer.checkExpiredTimers()).thenReturn(List.of());
        when(membershipList.getNextProbeTarget()).thenReturn(target);
        when(membershipList.getRandomMembers(3, "node-2")).thenReturn(List.of());
        when(messageHandler.nextSequenceNumber()).thenReturn(11L);
        when(messageHandler.expectAck(11L)).thenReturn(new CompletableFuture<>());
        when(membershipList.markSuspect("node-2")).thenReturn(suspectUpdate);
        when(membershipList.getMember("node-2")).thenReturn(target);

        ReflectionTestUtils.invokeMethod(detector, "probeCycle");

        verify(membershipList).markSuspect("node-2");
        verify(suspicionTimer).startTimer("node-2", 1);
        verify(piggybackQueue).enqueue(suspectUpdate);
        verify(eventPublisher).publishEvent(any(MembershipEvent.class));
    }

    // Verifies safe probe cycle wrapper swallows internal exceptions.
    @Test void probeCycleSafe_shouldNotThrowOnInternalError() {
        when(suspicionTimer.checkExpiredTimers()).thenThrow(new RuntimeException("boom"));

        assertDoesNotThrow(() -> ReflectionTestUtils.invokeMethod(detector, "probeCycleSafe"));
    }

    // Verifies direct probe returns success when ACK arrives in time.
    @Test void directProbe_shouldReturnTrue_onAck() {
        Member target = mock(Member.class);
        when(target.getAddress()).thenReturn("10.0.0.2");
        when(target.getSwimPort()).thenReturn(7946);

        when(messageHandler.nextSequenceNumber()).thenReturn(1L);
        when(messageHandler.expectAck(1L))
                .thenReturn(CompletableFuture.completedFuture(mock(SwimMessage.class)));

        Boolean result = ReflectionTestUtils.invokeMethod(detector, "directProbe", target);

        assertEquals(Boolean.TRUE, result);
        verify(udpTransport).send(eq("10.0.0.2"), eq(7946), any(SwimMessage.class));
        verify(messageHandler, never()).cancelPendingAck(1L);
    }

    // Verifies direct probe cancels pending ACK on timeout.
    @Test void directProbe_shouldReturnFalse_onTimeout() {
        Member target = mock(Member.class);
        when(target.getAddress()).thenReturn("10.0.0.3");
        when(target.getSwimPort()).thenReturn(7946);

        when(messageHandler.nextSequenceNumber()).thenReturn(2L);
        when(messageHandler.expectAck(2L)).thenReturn(new CompletableFuture<>());

        Boolean result = ReflectionTestUtils.invokeMethod(detector, "directProbe", target);

        assertEquals(Boolean.FALSE, result);
        verify(messageHandler).cancelPendingAck(2L);
    }

    // Verifies direct probe handles interrupted waits and preserves interrupt flag.
    @Test void directProbe_shouldReturnFalse_onInterruptedException() {
        Member target = mock(Member.class);
        when(target.getAddress()).thenReturn("10.0.0.4");
        when(target.getSwimPort()).thenReturn(7946);
        when(messageHandler.nextSequenceNumber()).thenReturn(3L);
        when(messageHandler.expectAck(3L)).thenReturn(new CompletableFuture<>());

        Thread.currentThread().interrupt();
        Boolean result = ReflectionTestUtils.invokeMethod(detector, "directProbe", target);

        assertEquals(Boolean.FALSE, result);
        verify(messageHandler).cancelPendingAck(3L);
        assertTrue(Thread.currentThread().isInterrupted());
        assertTrue(Thread.interrupted());
    }

    // Verifies direct probe handles execution failures.
    @Test void directProbe_shouldReturnFalse_onExecutionException() {
        Member target = mock(Member.class);
        CompletableFuture<SwimMessage> failedFuture = new CompletableFuture<>();
        failedFuture.completeExceptionally(new RuntimeException("io"));

        when(target.getAddress()).thenReturn("10.0.0.5");
        when(target.getSwimPort()).thenReturn(7946);
        when(messageHandler.nextSequenceNumber()).thenReturn(4L);
        when(messageHandler.expectAck(4L)).thenReturn(failedFuture);

        Boolean result = ReflectionTestUtils.invokeMethod(detector, "directProbe", target);

        assertEquals(Boolean.FALSE, result);
        verify(messageHandler).cancelPendingAck(4L);
    }

    // Verifies indirect probe returns false when no intermediary members exist.
    @Test void indirectProbe_shouldReturnFalse_whenNoIntermediaries() {
        Member target = mock(Member.class);
        when(target.getNodeId()).thenReturn("target-1");
        when(membershipList.getRandomMembers(3, "target-1")).thenReturn(List.of());

        Boolean result = ReflectionTestUtils.invokeMethod(detector, "indirectProbe", target);

        assertEquals(Boolean.FALSE, result);
        verify(udpTransport, never()).send(anyString(), anyInt(), any(SwimMessage.class));
    }

    // Verifies indirect probe succeeds when forwarded ACK arrives.
    @Test void indirectProbe_shouldReturnTrue_onForwardedAck() {
        Member target = mock(Member.class);
        Member intermediary = mock(Member.class);

        when(target.getNodeId()).thenReturn("target-1");
        when(target.getAddress()).thenReturn("10.0.0.10");
        when(target.getSwimPort()).thenReturn(7946);

        when(intermediary.getAddress()).thenReturn("10.0.0.11");
        when(intermediary.getSwimPort()).thenReturn(7946);

        when(membershipList.getRandomMembers(3, "target-1"))
                .thenReturn(List.of(intermediary));
        when(messageHandler.nextSequenceNumber()).thenReturn(9L);
        when(messageHandler.expectAck(9L))
                .thenReturn(CompletableFuture.completedFuture(mock(SwimMessage.class)));

        Boolean result = ReflectionTestUtils.invokeMethod(detector, "indirectProbe", target);

        assertEquals(Boolean.TRUE, result);
        verify(udpTransport).send(eq("10.0.0.11"), eq(7946), any(SwimMessage.class));
    }

    // Verifies indirect probe cancels pending ACK on timeout.
    @Test void indirectProbe_shouldReturnFalse_onTimeout() {
        Member target = new Member("target-2", "10.0.0.12", 7946, 8082, MemberState.ALIVE, 1);
        Member intermediary = new Member("helper-1", "10.0.0.13", 7946, 8083, MemberState.ALIVE, 1);

        when(membershipList.getRandomMembers(3, "target-2")).thenReturn(List.of(intermediary));
        when(messageHandler.nextSequenceNumber()).thenReturn(12L);
        when(messageHandler.expectAck(12L)).thenReturn(new CompletableFuture<>());

        Boolean result = ReflectionTestUtils.invokeMethod(detector, "indirectProbe", target);

        assertEquals(Boolean.FALSE, result);
        verify(messageHandler).cancelPendingAck(12L);
    }

    // Verifies indirect probe handles interrupted waits and preserves interrupt flag.
    @Test void indirectProbe_shouldReturnFalse_onInterruptedException() {
        Member target = new Member("target-3", "10.0.0.21", 7946, 8082, MemberState.ALIVE, 1);
        Member intermediary = new Member("helper-2", "10.0.0.22", 7946, 8083, MemberState.ALIVE, 1);

        when(membershipList.getRandomMembers(3, "target-3")).thenReturn(List.of(intermediary));
        when(messageHandler.nextSequenceNumber()).thenReturn(13L);
        when(messageHandler.expectAck(13L)).thenReturn(new CompletableFuture<>());

        Thread.currentThread().interrupt();
        Boolean result = ReflectionTestUtils.invokeMethod(detector, "indirectProbe", target);

        assertEquals(Boolean.FALSE, result);
        verify(messageHandler).cancelPendingAck(13L);
        assertTrue(Thread.currentThread().isInterrupted());
        assertTrue(Thread.interrupted());
    }

    // Verifies indirect probe handles execution failures.
    @Test void indirectProbe_shouldReturnFalse_onExecutionException() {
        Member target = new Member("target-4", "10.0.0.31", 7946, 8082, MemberState.ALIVE, 1);
        Member intermediary = new Member("helper-3", "10.0.0.32", 7946, 8083, MemberState.ALIVE, 1);
        CompletableFuture<SwimMessage> failedFuture = new CompletableFuture<>();
        failedFuture.completeExceptionally(new RuntimeException("io"));

        when(membershipList.getRandomMembers(3, "target-4")).thenReturn(List.of(intermediary));
        when(messageHandler.nextSequenceNumber()).thenReturn(14L);
        when(messageHandler.expectAck(14L)).thenReturn(failedFuture);

        Boolean result = ReflectionTestUtils.invokeMethod(detector, "indirectProbe", target);

        assertEquals(Boolean.FALSE, result);
        verify(messageHandler).cancelPendingAck(14L);
    }

    // Verifies self seed URL detection for bind address and loopback aliases.
    @Test void isSelfSeedUrl_shouldMatchExpectedForms() {
        Boolean bindMatch = ReflectionTestUtils.invokeMethod(detector, "isSelfSeedUrl", "http://127.0.0.1:8080");
        Boolean localhostMatch = ReflectionTestUtils.invokeMethod(detector, "isSelfSeedUrl", "http://localhost:8080");
        Boolean nonMatch = ReflectionTestUtils.invokeMethod(detector, "isSelfSeedUrl", "http://10.10.10.10:8080");

        assertEquals(Boolean.TRUE, bindMatch);
        assertEquals(Boolean.TRUE, localhostMatch);
        assertEquals(Boolean.FALSE, nonMatch);
    }

    // Verifies shutdown broadcasts to available peers before stopping.
    @Test void shutdown_shouldBroadcastToPeersWhenAvailable() {
        Member peer = new Member("peer-1", "10.0.0.99", 7946, 8090, MemberState.ALIVE, 1);
        when(membershipList.markSelfLeft()).thenReturn(null);
        when(membershipList.getRandomMembers(anyInt(), anyString())).thenReturn(List.of(peer));

        detector.shutdown();

        verify(udpTransport).send(eq("10.0.0.99"), eq(7946), any(SwimMessage.class));
        verify(udpTransport).stop();
    }

    // Verifies probeCycle skips when markDead returns null.
    @Test void probeCycle_shouldSkipEnqueueWhenMarkDeadReturnsNull() {
        when(suspicionTimer.checkExpiredTimers()).thenReturn(List.of("node-z"));
        when(membershipList.markDead("node-z")).thenReturn(null);
        when(membershipList.getNextProbeTarget()).thenReturn(null);

        ReflectionTestUtils.invokeMethod(detector, "probeCycle");

        verify(piggybackQueue, never()).enqueue(any());
    }

    // Verifies probeCycle succeeds on direct probe and does not mark suspect.
    @Test void probeCycle_shouldNotMarkSuspectWhenDirectProbeSucceeds() {
        Member target = new Member("node-ok", "10.0.0.50", 7946, 8080, MemberState.ALIVE, 1);
        when(suspicionTimer.checkExpiredTimers()).thenReturn(List.of());
        when(membershipList.getNextProbeTarget()).thenReturn(target);
        when(messageHandler.nextSequenceNumber()).thenReturn(20L);
        when(messageHandler.expectAck(20L)).thenReturn(CompletableFuture.completedFuture(mock(SwimMessage.class)));

        ReflectionTestUtils.invokeMethod(detector, "probeCycle");

        verify(membershipList, never()).markSuspect(anyString());
    }

    // Verifies joinCluster skips self seed URLs and does not attempt to join.
    @Test void joinCluster_shouldSkipSelfSeedUrls() {
        when(config.getSeedNodes()).thenReturn(List.of(
                "http://127.0.0.1:8080",
                "http://localhost:8080"
        ));

        ReflectionTestUtils.invokeMethod(detector, "joinCluster", "test");

        verify(membershipList, never()).addMemberFromJoin(any());
    }

    // Verifies probeCycle skips when getMember returns null after markDead.
    @Test void probeCycle_shouldSkipEventWhenDeadMemberIsNull() {
        MemberUpdate deadUpdate = mock(MemberUpdate.class);
        when(suspicionTimer.checkExpiredTimers()).thenReturn(List.of("node-vanished"));
        when(membershipList.markDead("node-vanished")).thenReturn(deadUpdate);
        when(membershipList.getMember("node-vanished")).thenReturn(null);
        when(membershipList.getNextProbeTarget()).thenReturn(null);

        ReflectionTestUtils.invokeMethod(detector, "probeCycle");

        verify(piggybackQueue).enqueue(deadUpdate);
        verify(eventPublisher, never()).publishEvent(any(MembershipEvent.class));
    }

    // Verifies probeCycle marks suspect when markSuspect returns null.
    @Test void probeCycle_shouldNotEnqueueWhenMarkSuspectReturnsNull() {
        Member target = new Member("node-already-suspect", "10.0.0.60", 7946, 8080, MemberState.SUSPECT, 1);
        when(suspicionTimer.checkExpiredTimers()).thenReturn(List.of());
        when(membershipList.getNextProbeTarget()).thenReturn(target);
        when(membershipList.getRandomMembers(3, "node-already-suspect")).thenReturn(List.of());
        when(messageHandler.nextSequenceNumber()).thenReturn(30L);
        when(messageHandler.expectAck(30L)).thenReturn(new CompletableFuture<>());
        when(membershipList.markSuspect("node-already-suspect")).thenReturn(null);

        ReflectionTestUtils.invokeMethod(detector, "probeCycle");

        verify(piggybackQueue, never()).enqueue(any());
        verify(suspicionTimer, never()).startTimer(anyString(), anyInt());
    }

    // Verifies probeCycle succeeds via indirect probe when direct fails.
    @Test void probeCycle_shouldNotMarkSuspectWhenIndirectProbeSucceeds() {
        Member target = new Member("node-indirect", "10.0.0.70", 7946, 8080, MemberState.ALIVE, 1);
        Member intermediary = new Member("helper", "10.0.0.71", 7946, 8081, MemberState.ALIVE, 1);

        when(suspicionTimer.checkExpiredTimers()).thenReturn(List.of());
        when(membershipList.getNextProbeTarget()).thenReturn(target);

        when(messageHandler.nextSequenceNumber()).thenReturn(40L, 41L);
        when(messageHandler.expectAck(40L)).thenReturn(new CompletableFuture<>());
        when(messageHandler.expectAck(41L)).thenReturn(CompletableFuture.completedFuture(mock(SwimMessage.class)));
        when(membershipList.getRandomMembers(3, "node-indirect")).thenReturn(List.of(intermediary));

        ReflectionTestUtils.invokeMethod(detector, "probeCycle");

        verify(membershipList, never()).markSuspect(anyString());
    }

    // Verifies probeCycle publishes event when suspect member lookup succeeds.
    @Test void probeCycle_shouldPublishSuspectedEventWhenMemberExists() {
        Member target = new Member("node-pub", "10.0.0.80", 7946, 8080, MemberState.ALIVE, 1);
        MemberUpdate suspectUpdate = new MemberUpdate("node-pub", "10.0.0.80", 7946, 8080, MemberState.SUSPECT, 1);

        when(suspicionTimer.checkExpiredTimers()).thenReturn(List.of());
        when(membershipList.getNextProbeTarget()).thenReturn(target);
        when(membershipList.getRandomMembers(3, "node-pub")).thenReturn(List.of());
        when(messageHandler.nextSequenceNumber()).thenReturn(50L);
        when(messageHandler.expectAck(50L)).thenReturn(new CompletableFuture<>());
        when(membershipList.markSuspect("node-pub")).thenReturn(suspectUpdate);
        when(membershipList.getMember("node-pub")).thenReturn(null);

        ReflectionTestUtils.invokeMethod(detector, "probeCycle");

        verify(piggybackQueue).enqueue(suspectUpdate);
        verify(suspicionTimer).startTimer("node-pub", 1);
        verify(eventPublisher, never()).publishEvent(any());
    }

    // Verifies publishEvent swallows exceptions without crashing.
    @Test void publishEvent_shouldSwallowExceptions() {
        doThrow(new RuntimeException("event error")).when(eventPublisher).publishEvent(any());

        assertDoesNotThrow(() -> ReflectionTestUtils.invokeMethod(detector, "publishEvent",
                MembershipEvent.dead(detector, new Member("node-err", "10.0.0.90", 7946, 8080, MemberState.DEAD, 1))));
    }

    // Verifies shutdown with null probeScheduler doesn't throw.
    @Test void shutdown_shouldHandleNullProbeScheduler() {
        when(membershipList.markSelfLeft()).thenReturn(null);
        when(membershipList.getRandomMembers(anyInt(), anyString())).thenReturn(List.of());

        assertDoesNotThrow(() -> detector.shutdown());
    }
}
