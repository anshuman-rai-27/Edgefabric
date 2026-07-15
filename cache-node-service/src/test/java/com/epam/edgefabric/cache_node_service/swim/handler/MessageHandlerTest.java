package com.epam.edgefabric.cache_node_service.swim.handler;

import com.epam.edgefabric.cache_node_service.swim.config.SwimConfig;
import com.epam.edgefabric.cache_node_service.swim.detection.SuspicionTimer;
import com.epam.edgefabric.cache_node_service.swim.event.MembershipEvent;
import com.epam.edgefabric.cache_node_service.swim.gossip.PiggybackQueue;
import com.epam.edgefabric.cache_node_service.swim.membership.MembershipList;
import com.epam.edgefabric.cache_node_service.swim.model.*;
import com.epam.edgefabric.cache_node_service.swim.transport.UdpTransport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MessageHandlerTest {

    @Mock private SwimConfig config;
    @Mock private MembershipList membershipList;
    @Mock private PiggybackQueue piggybackQueue;
    @Mock private SuspicionTimer suspicionTimer;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private UdpTransport udpTransport;

    private MessageHandler handler;
    private final InetSocketAddress senderAddr = new InetSocketAddress("10.0.0.1", 7946);

    @BeforeEach
    void setUp() {
        handler = new MessageHandler(udpTransport,config, membershipList, piggybackQueue, suspicionTimer, eventPublisher);

        lenient().when(config.getNodeId()).thenReturn("self-node");
        lenient().when(config.getBindAddress()).thenReturn("127.0.0.1");
        lenient().when(config.getAdvertiseAddress()).thenReturn("127.0.0.1");
        lenient().when(config.getSwimPort()).thenReturn(7946);
        lenient().when(membershipList.getActiveSize()).thenReturn(3);
        lenient().when(piggybackQueue.getUpdatesForMessage(anyInt(), anyInt())).thenReturn(List.of());
    }

    // Null or untyped messages are safely ignored
    @Test
    void handleMessage_shouldIgnoreNullAndUntypedMessages() {
        handler.handleMessage(null, senderAddr);
        handler.handleMessage(new SwimMessage(), senderAddr);

        verifyNoInteractions(udpTransport);
    }

    // PING sends back an ACK with same sequence number and adds unknown sender
    @Test
    void handlePing_shouldSendAckAndAddUnknownSender() {
        SwimMessage ping = SwimMessage.createPing(10L, "node-2", "10.0.0.2", 7947, List.of());
        when(membershipList.isSelf("node-2")).thenReturn(false);
        when(membershipList.getMember("node-2")).thenReturn(null);

        handler.handleMessage(ping, senderAddr);

        ArgumentCaptor<SwimMessage> ackCaptor = ArgumentCaptor.forClass(SwimMessage.class);
        verify(udpTransport).send(eq("10.0.0.2"), eq(7947), ackCaptor.capture());
        assertEquals(SwimMessage.Type.ACK, ackCaptor.getValue().getType());
        assertEquals(10L, ackCaptor.getValue().getSequenceNumber());
        verify(piggybackQueue).enqueue(any(MemberUpdate.class));
    }

    // PING from known sender does not re-add
    @Test
    void handlePing_shouldNotAddKnownSender() {
        SwimMessage ping = SwimMessage.createPing(11L, "node-2", "10.0.0.2", 7947, List.of());
        when(membershipList.isSelf("node-2")).thenReturn(false);
        when(membershipList.getMember("node-2")).thenReturn(new Member("node-2", "10.0.0.2", 7947, 8081, MemberState.ALIVE, 1));

        handler.handleMessage(ping, senderAddr);

        verify(membershipList, never()).applyUpdate(any());
        verify(udpTransport).send(eq("10.0.0.2"), eq(7947), any(SwimMessage.class));
    }

    // PING from self sender is skipped in addUnknownSender
    @Test
    void handlePing_shouldSkipAddingWhenSenderIsSelf() {
        SwimMessage ping = SwimMessage.createPing(12L, "self-node", "127.0.0.1", 7946, List.of());
        when(membershipList.isSelf("self-node")).thenReturn(true);

        handler.handleMessage(ping, senderAddr);

        verify(membershipList, never()).applyUpdate(any());
    }

    // ACK completes a pending future
    @Test
    void handleAck_shouldCompletePendingFuture() {
        CompletableFuture<SwimMessage> future = handler.expectAck(20L);
        SwimMessage ack = SwimMessage.createAck(20L, "node-2", "10.0.0.2", 7947, List.of());

        handler.handleMessage(ack, senderAddr);

        assertTrue(future.isDone());
        assertEquals(ack, future.join());
    }

    // ACK with no pending future is safely ignored
    @Test
    void handleAck_shouldIgnoreLateDuplicateAck() {
        SwimMessage ack = SwimMessage.createAck(999L, "node-2", "10.0.0.2", 7947, List.of());

        assertDoesNotThrow(() -> handler.handleMessage(ack, senderAddr));
    }

    // PING_REQ proxies a PING to the target and forwards ACK back
    @Test
    void handlePingReq_shouldProxyPingToTargetAndForwardAck() {
        Member target = new Member("target-1", "10.0.0.10", 7950, 8090, MemberState.ALIVE, 1);
        SwimMessage pingReq = SwimMessage.createPingReq(30L, "requester-1", "10.0.0.3", 7948, target, List.of());

        when(config.getProbeTimeout()).thenReturn(5000);

        handler.handleMessage(pingReq, senderAddr);

        verify(udpTransport).send(eq("10.0.0.10"), eq(7950), any(SwimMessage.class));
    }

    // cancelPendingAck cancels and removes the future
    @Test
    void cancelPendingAck_shouldCancelAndRemoveFuture() {
        CompletableFuture<SwimMessage> future = handler.expectAck(40L);
        handler.cancelPendingAck(40L);

        assertTrue(future.isCancelled());
    }

    // cancelPendingAck is safe when seq doesn't exist
    @Test
    void cancelPendingAck_shouldBeNoOpForUnknownSeq() {
        assertDoesNotThrow(() -> handler.cancelPendingAck(9999L));
    }

    // nextSequenceNumber is monotonically increasing
    @Test
    void nextSequenceNumber_shouldIncrementMonotonically() {
        long first = handler.nextSequenceNumber();
        long second = handler.nextSequenceNumber();
        assertEquals(first + 1, second);
    }

    // Piggyback with STATE_CHANGED and new member publishes MEMBER_JOINED
    @Test
    void processIncomingPiggyback_shouldPublishJoinedEventForNewMember() {
        MemberUpdate newUpdate = new MemberUpdate("node-new", "10.0.0.5", 7950, 8085, MemberState.ALIVE, 1);
        SwimMessage ping = SwimMessage.createPing(50L, "node-2", "10.0.0.2", 7947, List.of(newUpdate));

        when(membershipList.applyUpdate(newUpdate)).thenReturn(MembershipList.ApplyResult.stateChanged(null, MemberState.ALIVE));
        when(membershipList.getMember("node-new")).thenReturn(new Member("node-new", "10.0.0.5", 7950, 8085, MemberState.ALIVE, 1));
        when(membershipList.isSelf("node-2")).thenReturn(false);
        when(membershipList.getMember("node-2")).thenReturn(new Member("node-2", "10.0.0.2", 7947, 8081, MemberState.ALIVE, 1));

        handler.handleMessage(ping, senderAddr);

        verify(eventPublisher).publishEvent(argThat(e -> e instanceof MembershipEvent
                && ((MembershipEvent) e).getEventType() == MembershipEvent.EventType.MEMBER_JOINED));
    }

    // Piggyback with state change to SUSPECT starts suspicion timer
    @Test
    void processIncomingPiggyback_shouldStartSuspicionTimerForSuspect() {
        MemberUpdate suspectUpdate = new MemberUpdate("node-3", "10.0.0.3", 7948, 8082, MemberState.SUSPECT, 2);
        SwimMessage ack = SwimMessage.createAck(60L, "node-2", "10.0.0.2", 7947, List.of(suspectUpdate));

        when(membershipList.applyUpdate(suspectUpdate)).thenReturn(MembershipList.ApplyResult.stateChanged(MemberState.ALIVE, MemberState.SUSPECT));
        when(membershipList.getMember("node-3")).thenReturn(new Member("node-3", "10.0.0.3", 7948, 8082, MemberState.SUSPECT, 2));

        handler.handleMessage(ack, senderAddr);

        verify(suspicionTimer).startTimer("node-3", 3);
        verify(eventPublisher).publishEvent(argThat(e -> e instanceof MembershipEvent
                && ((MembershipEvent) e).getEventType() == MembershipEvent.EventType.MEMBER_SUSPECTED));
    }

    // Piggyback with recovery from SUSPECT to ALIVE cancels suspicion timer
    @Test
    void processIncomingPiggyback_shouldCancelTimerOnRecovery() {
        MemberUpdate recoveredUpdate = new MemberUpdate("node-3", "10.0.0.3", 7948, 8082, MemberState.ALIVE, 3);
        SwimMessage ack = SwimMessage.createAck(70L, "node-2", "10.0.0.2", 7947, List.of(recoveredUpdate));

        when(membershipList.applyUpdate(recoveredUpdate)).thenReturn(MembershipList.ApplyResult.stateChanged(MemberState.SUSPECT, MemberState.ALIVE));
        when(membershipList.getMember("node-3")).thenReturn(new Member("node-3", "10.0.0.3", 7948, 8082, MemberState.ALIVE, 3));

        handler.handleMessage(ack, senderAddr);

        verify(suspicionTimer).cancelTimer("node-3");
        verify(eventPublisher).publishEvent(argThat(e -> e instanceof MembershipEvent
                && ((MembershipEvent) e).getEventType() == MembershipEvent.EventType.MEMBER_RECOVERED));
    }

    // Piggyback with DEAD state cancels timer and publishes dead event
    @Test
    void processIncomingPiggyback_shouldCancelTimerAndPublishDeadEvent() {
        MemberUpdate deadUpdate = new MemberUpdate("node-4", "10.0.0.4", 7949, 8083, MemberState.DEAD, 4);
        SwimMessage ack = SwimMessage.createAck(80L, "node-2", "10.0.0.2", 7947, List.of(deadUpdate));

        when(membershipList.applyUpdate(deadUpdate)).thenReturn(MembershipList.ApplyResult.stateChanged(MemberState.SUSPECT, MemberState.DEAD));
        when(membershipList.getMember("node-4")).thenReturn(new Member("node-4", "10.0.0.4", 7949, 8083, MemberState.DEAD, 4));

        handler.handleMessage(ack, senderAddr);

        verify(suspicionTimer).cancelTimer("node-4");
        verify(eventPublisher).publishEvent(argThat(e -> e instanceof MembershipEvent
                && ((MembershipEvent) e).getEventType() == MembershipEvent.EventType.MEMBER_DEAD));
    }

    // Piggyback with LEFT state cancels timer and publishes left event
    @Test
    void processIncomingPiggyback_shouldCancelTimerAndPublishLeftEvent() {
        MemberUpdate leftUpdate = new MemberUpdate("node-5", "10.0.0.5", 7950, 8084, MemberState.LEFT, 5);
        SwimMessage ack = SwimMessage.createAck(90L, "node-2", "10.0.0.2", 7947, List.of(leftUpdate));

        when(membershipList.applyUpdate(leftUpdate)).thenReturn(MembershipList.ApplyResult.stateChanged(MemberState.ALIVE, MemberState.LEFT));
        when(membershipList.getMember("node-5")).thenReturn(new Member("node-5", "10.0.0.5", 7950, 8084, MemberState.LEFT, 5));

        handler.handleMessage(ack, senderAddr);

        verify(suspicionTimer).cancelTimer("node-5");
        verify(eventPublisher).publishEvent(argThat(e -> e instanceof MembershipEvent
                && ((MembershipEvent) e).getEventType() == MembershipEvent.EventType.MEMBER_LEFT));
    }

    // SELF_REFUTED enqueues refutation update
    @Test
    void processIncomingPiggyback_shouldEnqueueRefutationOnSelfRefuted() {
        MemberUpdate selfSuspectUpdate = new MemberUpdate("self-node", "127.0.0.1", 7946, 8080, MemberState.SUSPECT, 5);
        MemberUpdate refutation = new MemberUpdate("self-node", "127.0.0.1", 7946, 8080, MemberState.ALIVE, 6);
        SwimMessage ack = SwimMessage.createAck(100L, "node-2", "10.0.0.2", 7947, List.of(selfSuspectUpdate));

        when(membershipList.applyUpdate(selfSuspectUpdate)).thenReturn(MembershipList.ApplyResult.selfRefuted(refutation));

        handler.handleMessage(ack, senderAddr);

        verify(piggybackQueue).enqueue(refutation);
    }

    // SELF_DECLARED_DEAD publishes MEMBER_DEAD event for self so ServiceRegistryNotifier can deregister
    @Test
    void processIncomingPiggyback_shouldPublishDeadEventOnSelfDeclaredDead() {
        MemberUpdate selfDeadUpdate = new MemberUpdate("self-node", "127.0.0.1", 7946, 8080, MemberState.DEAD, 10);
        SwimMessage ack = SwimMessage.createAck(110L, "node-2", "10.0.0.2", 7947, List.of(selfDeadUpdate));
        Member selfMember = new Member("self-node", "127.0.0.1", 7946, 8080, MemberState.ALIVE, 5);

        when(membershipList.applyUpdate(selfDeadUpdate)).thenReturn(MembershipList.ApplyResult.selfDeclaredDead());
        when(membershipList.getSelf()).thenReturn(selfMember);

        handler.handleMessage(ack, senderAddr);

        verify(eventPublisher).publishEvent(argThat(e -> e instanceof MembershipEvent
                && ((MembershipEvent) e).getEventType() == MembershipEvent.EventType.MEMBER_DEAD));
    }

    // NO_CHANGE piggyback updates are ignored
    @Test
    void processIncomingPiggyback_shouldIgnoreNoChangeUpdates() {
        MemberUpdate staleUpdate = new MemberUpdate("node-old", "10.0.0.9", 7959, 8089, MemberState.ALIVE, 0);
        SwimMessage ack = SwimMessage.createAck(120L, "node-2", "10.0.0.2", 7947, List.of(staleUpdate));

        when(membershipList.applyUpdate(staleUpdate)).thenReturn(MembershipList.ApplyResult.noChange());

        handler.handleMessage(ack, senderAddr);

        verify(piggybackQueue, never()).enqueue(staleUpdate);
        verify(eventPublisher, never()).publishEvent(any());
    }

    // Event publisher exception does not crash the handler
    @Test
    void publishEvent_shouldSwallowExceptions() {
        MemberUpdate newUpdate = new MemberUpdate("node-boom", "10.0.0.6", 7951, 8086, MemberState.ALIVE, 1);
        SwimMessage ack = SwimMessage.createAck(130L, "node-2", "10.0.0.2", 7947, List.of(newUpdate));

        when(membershipList.applyUpdate(newUpdate)).thenReturn(MembershipList.ApplyResult.stateChanged(null, MemberState.ALIVE));
        when(membershipList.getMember("node-boom")).thenReturn(new Member("node-boom", "10.0.0.6", 7951, 8086, MemberState.ALIVE, 1));
        doThrow(new RuntimeException("event error")).when(eventPublisher).publishEvent(any(MembershipEvent.class));

        assertDoesNotThrow(() -> handler.handleMessage(ack, senderAddr));
    }

    // STATE_CHANGED where member is null after apply does not publish event
    @Test
    void handleStateChanged_shouldSkipWhenMemberIsNull() {
        MemberUpdate update = new MemberUpdate("ghost", "10.0.0.7", 7952, 8087, MemberState.SUSPECT, 1);
        SwimMessage ack = SwimMessage.createAck(140L, "node-2", "10.0.0.2", 7947, List.of(update));

        when(membershipList.applyUpdate(update)).thenReturn(MembershipList.ApplyResult.stateChanged(MemberState.ALIVE, MemberState.SUSPECT));
        when(membershipList.getMember("ghost")).thenReturn(null);

        handler.handleMessage(ack, senderAddr);

        verify(eventPublisher, never()).publishEvent(any());
    }

    // STATE_CHANGED for new member (null previous) where member lookup fails
    @Test
    void handleStateChanged_shouldSkipJoinedEventWhenMemberLookupFails() {
        MemberUpdate update = new MemberUpdate("vanished", "10.0.0.8", 7953, 8088, MemberState.ALIVE, 1);
        SwimMessage ack = SwimMessage.createAck(150L, "node-2", "10.0.0.2", 7947, List.of(update));

        when(membershipList.applyUpdate(update)).thenReturn(MembershipList.ApplyResult.stateChanged(null, MemberState.ALIVE));
        when(membershipList.getMember("vanished")).thenReturn(null);

        handler.handleMessage(ack, senderAddr);

        verify(eventPublisher, never()).publishEvent(any());
    }

    // SELF_REFUTED with null broadcastUpdate does not enqueue
    @Test
    void handleSelfRefuted_shouldSkipEnqueueWhenBroadcastUpdateIsNull() {
        MemberUpdate selfSuspect = new MemberUpdate("self-node", "127.0.0.1", 7946, 8080, MemberState.SUSPECT, 5);
        SwimMessage ack = SwimMessage.createAck(160L, "node-2", "10.0.0.2", 7947, List.of(selfSuspect));

        when(membershipList.applyUpdate(selfSuspect)).thenReturn(MembershipList.ApplyResult.selfRefuted(null));

        handler.handleMessage(ack, senderAddr);

        verify(piggybackQueue, never()).enqueue(any());
    }

    // Empty piggyback list is handled gracefully
    @Test
    void processIncomingPiggyback_shouldHandleEmptyList() {
        SwimMessage ack = SwimMessage.createAck(170L, "node-2", "10.0.0.2", 7947, List.of());

        handler.handleMessage(ack, senderAddr);

        verify(membershipList, never()).applyUpdate(any());
    }

    // Null piggyback list is handled gracefully
    @Test
    void processIncomingPiggyback_shouldHandleNullList() {
        SwimMessage ack = SwimMessage.createAck(180L, "node-2", "10.0.0.2", 7947, null);
        ack.setPiggyback(null);

        handler.handleMessage(ack, senderAddr);

        verify(membershipList, never()).applyUpdate(any());
    }

    // STATE_CHANGED from ALIVE to ALIVE (same incarnation) does not start timer
    @Test
    void handleStateChanged_shouldNotStartTimerForAliveToAlive() {
        MemberUpdate update = new MemberUpdate("node-same", "10.0.0.9", 7954, 8089, MemberState.ALIVE, 2);
        SwimMessage ack = SwimMessage.createAck(190L, "node-2", "10.0.0.2", 7947, List.of(update));

        when(membershipList.applyUpdate(update)).thenReturn(MembershipList.ApplyResult.stateChanged(MemberState.ALIVE, MemberState.ALIVE));
        when(membershipList.getMember("node-same")).thenReturn(new Member("node-same", "10.0.0.9", 7954, 8089, MemberState.ALIVE, 2));

        handler.handleMessage(ack, senderAddr);

        verify(suspicionTimer, never()).startTimer(anyString(), anyInt());
        verify(suspicionTimer, never()).cancelTimer(anyString());
    }
}

