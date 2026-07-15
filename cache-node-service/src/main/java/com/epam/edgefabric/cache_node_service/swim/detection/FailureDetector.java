package com.epam.edgefabric.cache_node_service.swim.detection;

import com.epam.edgefabric.cache_node_service.swim.config.SwimConfig;
import com.epam.edgefabric.cache_node_service.swim.event.MembershipEvent;
import com.epam.edgefabric.cache_node_service.swim.gossip.PiggybackQueue;
import com.epam.edgefabric.cache_node_service.swim.handler.MessageHandler;
import com.epam.edgefabric.cache_node_service.swim.membership.MembershipList;
import com.epam.edgefabric.cache_node_service.swim.model.*;
import com.epam.edgefabric.cache_node_service.swim.transport.UdpTransport;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class FailureDetector {

    private static final Logger log = LoggerFactory.getLogger(FailureDetector.class);
    public static final String SPLITTER = "═══════════════════════════════════════════";

    private final SwimConfig config;
    private final MembershipList membershipList;
    private final PiggybackQueue piggybackQueue;
    private final SuspicionTimer suspicionTimer;
    private final MessageHandler messageHandler;
    private final UdpTransport udpTransport;
    private final ApplicationEventPublisher eventPublisher;
    private final Timer probeTimer;

    private ScheduledExecutorService probeScheduler;
    private ExecutorService rejoinExecutor;

    private volatile boolean started = false;
    private final RestTemplate restTemplate;
    private int singletonCycles = 0;
    private volatile long nextSingletonRejoinAttemptAtMs = 0L;
    private final AtomicBoolean rejoinInProgress = new AtomicBoolean(false);

    public FailureDetector(RestTemplate restTemplate, SwimConfig config,
                           MembershipList membershipList,
                           PiggybackQueue piggybackQueue,
                           SuspicionTimer suspicionTimer,
                           MessageHandler messageHandler,
                           UdpTransport udpTransport,
                           ApplicationEventPublisher eventPublisher,
                           MeterRegistry meterRegistry) {
        this.restTemplate = restTemplate;
        this.config = config;
        this.membershipList = membershipList;
        this.piggybackQueue = piggybackQueue;
        this.suspicionTimer = suspicionTimer;
        this.messageHandler = messageHandler;
        this.udpTransport = udpTransport;
        this.eventPublisher = eventPublisher;
        this.probeTimer = meterRegistry.timer("swim_probe_duration_seconds");
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (started) return;
        started = true;

        log.info(SPLITTER);
        log.info("  SWIM Protocol starting");
        log.info("  Node: {}", config.getNodeId());
        log.info("  SWIM port: {}", config.getSwimPort());
        log.info("  HTTP port: {}", config.getHttpPort());
        log.info(SPLITTER);

        udpTransport.setMessageListener(messageHandler::handleMessage);

        udpTransport.start();

        // advertiseAddress is now resolved — update self member so gossip
        // and JoinRequest carry the correct routable IP, not the bind hostname.
        membershipList.updateSelfAddress(config.getAdvertiseAddress());

        joinCluster("startup");

        probeScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "swim-probe-scheduler");
            t.setDaemon(true);
            return t;
        });

        rejoinExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "swim-rejoin");
            t.setDaemon(true);
            return t;
        });

        probeScheduler.scheduleAtFixedRate(
                this::probeCycleSafe,
                config.getInitialProbeDelayMs(),
                config.getProbeInterval(),
                TimeUnit.MILLISECONDS
        );

        log.info("SWIM protocol started. Initial probe delay: {}ms. Probing every {}ms.",
                config.getInitialProbeDelayMs(), config.getProbeInterval());
    }

    private boolean joinCluster(String reason) {
        JoinRequest request = buildJoinRequest();

        for (String seedUrl : config.getSeedNodes()) {
            if (isSelfSeedUrl(seedUrl)) continue;
            if (tryJoinViaSeed(request, seedUrl)) return true;
        }

        if ("startup".equals(reason)) {
            log.info("No seed nodes reachable. Starting as FIRST node in cluster.");
        } else {
            log.debug("No seed nodes reachable during {} rejoin attempt.", reason);
        }
        return false;
    }

    private JoinRequest buildJoinRequest() {
        return new JoinRequest(
                config.getNodeId(),
                config.getAdvertiseAddress(),
                config.getSwimPort(),
                config.getHttpPort()
        );
    }

    /** Attempts a single seed. Returns true if the cluster was joined successfully. */
    private boolean tryJoinViaSeed(JoinRequest request, String seedUrl) {
        try {
            log.info("Attempting to join cluster via seed: {}", seedUrl);
            JoinResponse response = restTemplate.postForObject(
                    seedUrl + "/swim/join", request, JoinResponse.class);
            return handleJoinResponse(response, seedUrl);
        } catch (Exception e) {
            log.warn("Failed to join via {}: {}", seedUrl, e.getMessage());
            return false;
        }
    }

    /** Processes the seed's response. Returns true when join was accepted. */
    private boolean handleJoinResponse(JoinResponse response, String seedUrl) {
        if (response == null) return false;

        if (response.isAccepted()) {
            applyJoinMembers(response.getMembers());
            log.info("Successfully joined cluster via {}. Received {} members: {}",
                    seedUrl,
                    response.getMembers().size(),
                    response.getMembers().stream().map(MemberUpdate::getNodeId).toList());
            return true;
        }

        log.warn("Join rejected by {}: {}", seedUrl, response.getMessage());
        return false;
    }

    /** Adds every member from the join response to the local membership and piggyback queue. */
    private void applyJoinMembers(List<MemberUpdate> members) {
        for (MemberUpdate member : members) {
            membershipList.addMemberFromJoin(member);
            // Skip self — enqueuing a stale SUSPECT entry about ourselves
            // would cause peers to start suspicion timers.
            if (!member.getNodeId().equals(config.getNodeId())) {
                piggybackQueue.enqueue(member);
            }
        }
    }

    private boolean isSelfSeedUrl(String seedUrl) {
        // Check original bind address (hostname configured, e.g. "cache-node-1")
        String selfBind = "http://" + config.getBindAddress() + ":" + config.getHttpPort();
        // Check resolved advertise IP (numeric, e.g. "172.20.0.3")
        String selfAdvertise = config.getAdvertiseAddress() != null
                ? "http://" + config.getAdvertiseAddress() + ":" + config.getHttpPort()
                : "";
        String selfLocalhost = "http://localhost:" + config.getHttpPort();
        String self127 = "http://127.0.0.1:" + config.getHttpPort();

        return seedUrl.equalsIgnoreCase(selfBind)
                || seedUrl.equalsIgnoreCase(selfAdvertise)
                || seedUrl.equalsIgnoreCase(selfLocalhost)
                || seedUrl.equalsIgnoreCase(self127);
    }

    private void probeCycleSafe() {
        try {
            probeCycle();
        } catch (Exception e) {
            log.error("Error in probe cycle", e);
        }
    }

    private void probeCycle() {
        List<String> expiredNodes = suspicionTimer.checkExpiredTimers();
        for (String nodeId : expiredNodes) {
            MemberUpdate deadUpdate = membershipList.markDead(nodeId);
            if (deadUpdate != null) {
                piggybackQueue.enqueue(deadUpdate);
                Member deadMember = membershipList.getMember(nodeId);
                if (deadMember != null) {
                    publishEvent(MembershipEvent.dead(this, deadMember));
                }
            }
        }

        membershipList.removeExpiredDeadNodes(config.getDeadNodeReclaimTime());

        Member target = membershipList.getNextProbeTarget();
        if (target == null) {
            maybeRejoinWhenIsolated();
            log.trace("No probe target available (alone in cluster)");
            return;
        }

        singletonCycles = 0;

        log.debug("Probing {} ({}:{})", target.getNodeId(), target.getAddress(), target.getSwimPort());

        Timer.Sample probeSample = Timer.start();
        try {
            boolean directSuccess = directProbe(target);
            if (directSuccess) {
                log.trace("Direct probe succeeded for {}", target.getNodeId());
                return;
            }

            if (log.isTraceEnabled()) {
                log.trace("Direct probe failed for {}. Trying indirect probe...", target.getNodeId());
            }

            boolean indirectSuccess = indirectProbe(target);
            if (indirectSuccess) {
                if (log.isTraceEnabled()) {
                    log.trace("Indirect probe succeeded for {}", target.getNodeId());
                }
                return;
            }

            log.warn("All probes failed for {}. Marking as SUSPECT.", target.getNodeId());

            MemberUpdate suspectUpdate = membershipList.markSuspect(target.getNodeId());

            if (suspectUpdate != null) {
                piggybackQueue.enqueue(suspectUpdate);
                suspicionTimer.startTimer(target.getNodeId(), membershipList.getActiveSize());

                Member suspectedMember = membershipList.getMember(target.getNodeId());
                if (suspectedMember != null) {
                    publishEvent(MembershipEvent.suspected(this, suspectedMember));
                }
            }
        } finally {
            probeSample.stop(probeTimer);
        }
    }

    private void maybeRejoinWhenIsolated() {
        if (!config.isSingletonRejoinEnabled() || config.getSeedNodes().isEmpty()) {
            return;
        }
        if (membershipList.getActiveSize() > 1) {
            singletonCycles = 0;
            return;
        }

        singletonCycles++;
        if (singletonCycles < config.getSingletonRejoinTriggerCycles()) {
            return;
        }

        long now = System.currentTimeMillis();
        if (now < nextSingletonRejoinAttemptAtMs) {
            return;
        }

        // Guard: skip if a rejoin is already running (don't queue up a storm)
        if (!rejoinInProgress.compareAndSet(false, true)) {
            log.debug("Singleton rejoin already in progress for node {}, skipping.", config.getNodeId());
            return;
        }

        nextSingletonRejoinAttemptAtMs = now + config.getSingletonRejoinCooldownMs();
        singletonCycles = 0;
        log.warn("Node {} appears isolated (active peers: {}). Submitting async seed rejoin.",
                config.getNodeId(), membershipList.getActiveSize() - 1);

        // Run on dedicated executor — NEVER block the probe-scheduler thread.
        // Each seed HTTP call is bounded by the RestTemplate read timeout (default 5 s).
        rejoinExecutor.submit(() -> {
            try {
                if (joinCluster("singleton")) {
                    nextSingletonRejoinAttemptAtMs = 0L;
                }
            } finally {
                rejoinInProgress.set(false);
            }
        });
    }

    private boolean directProbe(Member target) {
        long seqNo = messageHandler.nextSequenceNumber();
        CompletableFuture<SwimMessage> ackFuture = messageHandler.expectAck(seqNo);
        udpTransport.send(target.getAddress(), target.getSwimPort(), buildPing(seqNo));
        return waitForAck(ackFuture, seqNo, config.getProbeTimeout(),
                "direct probe to " + target.getNodeId());
    }

    private boolean indirectProbe(Member target) {
        List<Member> intermediaries = membershipList.getRandomMembers(
                config.getIndirectProbes(), target.getNodeId());

        if (intermediaries.isEmpty()) {
            log.debug("No intermediaries available for indirect probe of {}", target.getNodeId());
            return false;
        }

        long seqNo = messageHandler.nextSequenceNumber();
        CompletableFuture<SwimMessage> ackFuture = messageHandler.expectAck(seqNo);
        List<MemberUpdate> piggyback = buildPiggyback();

        for (Member intermediary : intermediaries) {
            SwimMessage pingReq = SwimMessage.createPingReq(
                    seqNo,
                    config.getNodeId(),
                    config.getAdvertiseAddress(),
                    config.getSwimPort(),
                    target,
                    piggyback
            );
            udpTransport.send(intermediary.getAddress(), intermediary.getSwimPort(), pingReq);
            log.debug("PING_REQ sent to {} for target {} (seq={})",
                    intermediary.getNodeId(), target.getNodeId(), seqNo);
        }

        return waitForAck(ackFuture, seqNo, config.getIndirectProbeTimeout(),
                "indirect probe of " + target.getNodeId());
    }

    @PreDestroy
    public void shutdown() {
        log.info(SPLITTER);
        log.info("  SWIM Protocol shutting down gracefully");
        log.info(SPLITTER);

        MemberUpdate leftUpdate = membershipList.markSelfLeft();
        if (leftUpdate != null) {
            piggybackQueue.enqueue(leftUpdate);
        }

        broadcastShutdown();

        if (probeScheduler != null) {
            probeScheduler.shutdown();
            try {
                probeScheduler.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        if (rejoinExecutor != null) {
            rejoinExecutor.shutdownNow();
        }

        udpTransport.stop();

        suspicionTimer.cancelAll();

        log.info("SWIM protocol shutdown complete.");
    }

    private void broadcastShutdown() {
        try {
            for (Member peer : membershipList.getRandomMembers(3, config.getNodeId())) {
                udpTransport.send(peer.getAddress(), peer.getSwimPort(),
                        buildPing(messageHandler.nextSequenceNumber()));
            }
            Thread.sleep(100);
        } catch (InterruptedException e) {
            log.warn("Interrupted during shutdown broadcast: {}", e.getMessage());
            Thread.currentThread().interrupt();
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

    private boolean waitForAck(CompletableFuture<SwimMessage> ackFuture,
                               long seqNo, long timeoutMs, String errorCtx) {
        try {
            ackFuture.get(timeoutMs, TimeUnit.MILLISECONDS);
            return true;
        } catch (TimeoutException e) {
            messageHandler.cancelPendingAck(seqNo);
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            messageHandler.cancelPendingAck(seqNo);
            return false;
        } catch (ExecutionException e) {
            log.error("Error during {}", errorCtx, e);
            messageHandler.cancelPendingAck(seqNo);
            return false;
        }
    }

    private void publishEvent(MembershipEvent event) {
        try {
            eventPublisher.publishEvent(event);
        } catch (Exception e) {
            log.error("Error publishing event: {}", event, e);
        }
    }
}
