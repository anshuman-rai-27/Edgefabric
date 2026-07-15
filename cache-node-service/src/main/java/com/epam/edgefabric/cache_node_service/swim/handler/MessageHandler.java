package com.epam.edgefabric.cache_node_service.swim.handler;

import com.epam.edgefabric.cache_node_service.swim.config.SwimConfig;
import com.epam.edgefabric.cache_node_service.swim.detection.SuspicionTimer;
import com.epam.edgefabric.cache_node_service.swim.event.MembershipEvent;
import com.epam.edgefabric.cache_node_service.swim.gossip.PiggybackQueue;
import com.epam.edgefabric.cache_node_service.swim.membership.MembershipList;
import com.epam.edgefabric.cache_node_service.swim.model.Member;
import com.epam.edgefabric.cache_node_service.swim.model.MemberState;
import com.epam.edgefabric.cache_node_service.swim.model.MemberUpdate;
import com.epam.edgefabric.cache_node_service.swim.model.SwimMessage;
import com.epam.edgefabric.cache_node_service.swim.transport.UdpTransport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class MessageHandler {

    private static final Logger log = LoggerFactory.getLogger(MessageHandler.class);

    private final SwimConfig config;
    private final MembershipList membershipList;
    private final PiggybackQueue piggybackQueue;
    private final SuspicionTimer suspicionTimer;
    private final ApplicationEventPublisher eventPublisher;

    
    private final UdpTransport udpTransport;

    
    private final AtomicLong sequenceCounter = new AtomicLong(0);

    
    private final ConcurrentHashMap<Long, CompletableFuture<SwimMessage>>
            pendingAcks = new ConcurrentHashMap<>();

    public MessageHandler(UdpTransport udpTransport,SwimConfig config,
                          MembershipList membershipList,
                          PiggybackQueue piggybackQueue,
                          SuspicionTimer suspicionTimer,
                          ApplicationEventPublisher eventPublisher) {
        this.config = config;
        this.membershipList = membershipList;
        this.piggybackQueue = piggybackQueue;
        this.suspicionTimer = suspicionTimer;
        this.eventPublisher = eventPublisher;
        this.udpTransport = udpTransport;
    }


    
    public long nextSequenceNumber() {
        return sequenceCounter.incrementAndGet();
    }

    
    public CompletableFuture<SwimMessage> expectAck(long seqNo) {
        CompletableFuture<SwimMessage> future = new CompletableFuture<>();
        pendingAcks.put(seqNo, future);
        return future;
    }

    
    public void cancelPendingAck(long seqNo) {
        CompletableFuture<SwimMessage> future = pendingAcks.remove(seqNo);
        if (future != null) {
            future.cancel(true);
        }
    }

    
    public void handleMessage(SwimMessage message, InetSocketAddress senderAddr) {
        if (message == null || message.getType() == null) {
            log.warn("Received null or untyped message from {}", senderAddr);
            return;
        }

        switch (message.getType()) {
            case PING:
                handlePing(message);
                break;
            case ACK:
                handleAck(message);
                break;
            case PING_REQ:
                handlePingReq(message);
                break;
            default:
                log.warn("Unknown message type: {} from {}",
                        message.getType(), senderAddr);
        }
    }


    private void handlePing(SwimMessage ping) {
        if (log.isTraceEnabled()) {
            log.trace("PING received from {} (seq={})",
                    ping.getSenderNodeId(), ping.getSequenceNumber());
        }
        processIncomingPiggyback(ping.getPiggyback());
        addUnknownSender(ping);
        udpTransport.send(ping.getSenderAddress(), ping.getSenderSwimPort(),
                buildAck(ping.getSequenceNumber()));
        log.debug("ACK sent to {} (seq={})",
                ping.getSenderNodeId(), ping.getSequenceNumber());
    }

    
    private void handleAck(SwimMessage ack) {

        if (log.isTraceEnabled()) {
            log.trace("ACK received from {} (seq={})",
                    ack.getSenderNodeId(), ack.getSequenceNumber());
        }

        processIncomingPiggyback(ack.getPiggyback());

        CompletableFuture<SwimMessage> future =
                pendingAcks.remove(ack.getSequenceNumber());

        if (future != null) {
            future.complete(ack);
        } else {

            log.trace("No pending ACK for seq={} (late/duplicate)",
                    ack.getSequenceNumber());
        }
    }


    private void handlePingReq(SwimMessage pingReq) {
        log.debug("PING_REQ received from {} - probe target: {} (seq={})",
                pingReq.getSenderNodeId(),
                pingReq.getTargetNodeId(),
                pingReq.getSequenceNumber());

        processIncomingPiggyback(pingReq.getPiggyback());

        long proxySeqNo = nextSequenceNumber();
        CompletableFuture<SwimMessage> ackFuture = expectAck(proxySeqNo);
        udpTransport.send(pingReq.getTargetAddress(), pingReq.getTargetSwimPort(),
                buildPing(proxySeqNo));

        long originalSeqNo = pingReq.getSequenceNumber();
        String requesterAddr = pingReq.getRequesterAddress();
        int requesterPort = pingReq.getRequesterSwimPort();

        ackFuture
                .orTimeout(config.getProbeTimeout(),
                        java.util.concurrent.TimeUnit.MILLISECONDS)
                .thenAccept(targetAck -> {
                    log.debug("Target {} responded - forwarding ACK to {} (seq={})",
                            pingReq.getTargetNodeId(),
                            pingReq.getSenderNodeId(),
                            originalSeqNo);
                    udpTransport.send(requesterAddr, requesterPort, buildAck(originalSeqNo));
                })
                .exceptionally(ex -> {
                    log.debug("Target {} did not respond to proxy PING (seq={})",
                            pingReq.getTargetNodeId(), proxySeqNo);
                    cancelPendingAck(proxySeqNo);
                    return null;
                });
    }

    
    private void processIncomingPiggyback(List<MemberUpdate> updates) {
        if (updates == null || updates.isEmpty()) {
            return;
        }

        for (MemberUpdate update : updates) {
            MembershipList.ApplyResult result = membershipList.applyUpdate(update);

            switch (result.getAction()) {

                case STATE_CHANGED:
                    handleStateChanged(update, result);
                    break;

                case SELF_REFUTED:
                    handleSelfRefuted(result);
                    break;

                case SELF_DECLARED_DEAD:
                    handleSelfDeclaredDead();
                    break;

                case NO_CHANGE:

                    break;
            }
        }
    }

    
    private void handleStateChanged(MemberUpdate update, MembershipList.ApplyResult result) {

        piggybackQueue.enqueue(update);

        MemberState newState = result.getCurrentState();
        MemberState oldState = result.getPreviousState();

        if (oldState == null) {
            Member member = membershipList.getMember(update.getNodeId());
            if (member != null) {
                publishEvent(MembershipEvent.joined(this, member));
            }
            return;
        }

        Member member = membershipList.getMember(update.getNodeId());
        if (member == null) return;

        if (newState == MemberState.SUSPECT) {
            suspicionTimer.startTimer(
                    update.getNodeId(),
                    membershipList.getActiveSize());
            publishEvent(MembershipEvent.suspected(this, member));
        }

        else if (newState == MemberState.ALIVE
                && oldState == MemberState.SUSPECT) {
            suspicionTimer.cancelTimer(update.getNodeId());
            publishEvent(MembershipEvent.recovered(this, member));
        }

        else if (newState == MemberState.DEAD) {
            suspicionTimer.cancelTimer(update.getNodeId());
            publishEvent(MembershipEvent.dead(this, member));
        }

        else if (newState == MemberState.LEFT) {
            suspicionTimer.cancelTimer(update.getNodeId());
            publishEvent(MembershipEvent.left(this, member));
        }
    }

    
    private void handleSelfRefuted(MembershipList.ApplyResult result) {
        MemberUpdate refutation = result.getBroadcastUpdate();
        if (refutation != null) {
            piggybackQueue.enqueue(refutation);
            log.warn("Refutation enqueued: {} incarnation={}",
                    refutation.getNodeId(), refutation.getIncarnation());
            Member self = membershipList.getSelf();
            if (self != null) {
                publishEvent(MembershipEvent.selfRefuted(this, self));
            }
        }
    }

    
    private void handleSelfDeclaredDead() {
        log.error("===========================================");
        log.error("THIS NODE HAS BEEN DECLARED DEAD!");
        log.error("A rejoin is required to re-enter the cluster.");
        log.error("===========================================");

        Member self = membershipList.getSelf();
        if (self != null) {
            publishEvent(MembershipEvent.dead(this, self));
        }
    }

    
    private void addUnknownSender(SwimMessage message) {
        if (membershipList.isSelf(message.getSenderNodeId())) {
            return;
        }

        Member existing = membershipList.getMember(message.getSenderNodeId());
        if (existing == null) {
            log.info("Discovered unknown sender via PING: {}",
                    message.getSenderNodeId());

            MemberUpdate newMember = new MemberUpdate(
                    message.getSenderNodeId(),
                    message.getSenderAddress(),
                    message.getSenderSwimPort(),
                    0,  
                    MemberState.ALIVE,
                    0
            );
            membershipList.applyUpdate(newMember);
            piggybackQueue.enqueue(newMember);
        }
    }

    private List<MemberUpdate> buildPiggyback() {
        int clusterSize = membershipList.getActiveSize();
        return piggybackQueue.getUpdatesForMessage(
                PiggybackQueue.maxEntriesPerMessage(clusterSize), clusterSize);
    }

    private SwimMessage buildPing(long seqNo) {
        return SwimMessage.createPing(
                seqNo,
                config.getNodeId(),
                config.getAdvertiseAddress(),
                config.getSwimPort(),
                buildPiggyback()
        );
    }

    private SwimMessage buildAck(long seqNo) {
        return SwimMessage.createAck(
                seqNo,
                config.getNodeId(),
                config.getAdvertiseAddress(),
                config.getSwimPort(),
                buildPiggyback()
        );
    }

    private void publishEvent(MembershipEvent event) {
        try {
            log.info("Publishing membership event: {}", event);
            eventPublisher.publishEvent(event);
        } catch (Exception e) {
            log.error("Error publishing membership event: {}", event, e);
        }
    }
}

