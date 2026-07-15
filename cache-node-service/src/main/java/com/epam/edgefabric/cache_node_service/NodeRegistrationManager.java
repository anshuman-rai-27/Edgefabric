package com.epam.edgefabric.cache_node_service;

import com.epam.edgefabric.cache_node_service.dto.NodeRegistrationRequest;
import com.epam.edgefabric.cache_node_service.swim.config.SwimConfig;
import com.epam.edgefabric.cache_node_service.swim.event.MembershipEvent;
import com.epam.edgefabric.cache_node_service.swim.membership.MembershipList;
import com.epam.edgefabric.cache_node_service.swim.model.Member;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Enumeration;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
@RequiredArgsConstructor
public class NodeRegistrationManager {

    private final RestTemplate restTemplate;
    private final SwimConfig swimConfig;
    private final MembershipList membershipList;

    @Value("${registry.url}")
    private String registryUrl;

    @Value("${node.host}")
    private String host;

    @Value("${server.port}")
    private int port;

    @Value("${registry.retry.max-attempts:10}")
    private int maxAttempts;

    @Value("${registry.retry.delay:3000}")
    private long retryDelayMs;

    @Value("${registry.reregister.min-interval-ms:5000}")
    private long minReRegisterIntervalMs;

    @Value("${registry.heartbeat.interval-ms:300000}")
    private long heartbeatIntervalMs;

    private volatile long lastReRegisterAttemptAtMs = 0L;
    // tracks whether the initial startup registration succeeded
    private volatile boolean registered = false;

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        host = resolveHost(host);
        log.info("Resolved node host for registration: {}", host);
        register();
    }

    /**
     * Periodic heartbeat re-registration — ONLY for SR crash scenarios.
     *
     * With the wait-for-sr.sh Docker entrypoint, SR is guaranteed reachable
     * before Java starts, so normal VM restarts are handled gracefully.
     * This heartbeat (running every 5 minutes) is a safety net only:
     * if SR crashes/restarts long after all nodes have booted, the heartbeat
     * will re-register them when SR comes back up.
     *
     * Can be disabled by setting registry.heartbeat.interval-ms=0.
     */
    @Scheduled(fixedDelayString = "${registry.heartbeat.interval-ms:300000}",
               initialDelayString = "${registry.heartbeat.interval-ms:300000}")
    public void heartbeatRegistration() {
        if (heartbeatIntervalMs <= 0) {
            return; // disabled
        }
        log.debug("Heartbeat re-registration check for node {}", getSwimNodeId());
        try {
            sendRegistration();
            if (!registered) {
                log.info("Node {} registered successfully via heartbeat (startup registration had failed).",
                        getSwimNodeId());
                registered = true;
            }
        } catch (Exception e) {
            log.warn("Heartbeat re-registration failed for node {}: {}", getSwimNodeId(), e.getMessage());
        }
    }

    /**
     * If the configured host is "localhost" or "127.0.0.1" (default fallback),
     * auto-detect the first non-loopback site-local IP (e.g. 172.16.x.x).
     * This prevents nodes from registering with "localhost" after VM restarts
     * when the NODE_HOST env var is not set.
     */
    private String resolveHost(String configuredHost) {
        if (configuredHost != null
                && !"localhost".equalsIgnoreCase(configuredHost.trim())
                && !"127.0.0.1".equals(configuredHost.trim())) {
            return configuredHost; // explicitly configured - use as-is
        }
        log.warn("NODE_HOST is '{}' - attempting auto-detection of routable IP", configuredHost);
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface ni = interfaces.nextElement();
                if (ni.isLoopback() || !ni.isUp()) continue;
                Enumeration<InetAddress> addresses = ni.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress addr = addresses.nextElement();
                    if (!addr.isLoopbackAddress() && addr.isSiteLocalAddress()
                            && addr instanceof java.net.Inet4Address) {
                        log.info("Auto-detected routable IP: {} (interface: {})", addr.getHostAddress(), ni.getName());
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (SocketException e) {
            log.error("Failed to enumerate network interfaces for IP auto-detection", e);
        }
        log.error("Could not auto-detect a routable IP - falling back to '{}'. "
                + "Set NODE_HOST env variable explicitly to fix this.", configuredHost);
        return configuredHost;
    }

    @Async
    @EventListener
    public void onSelfRefuted(MembershipEvent event) {
        if (event.getEventType() != MembershipEvent.EventType.SELF_REFUTED) {
            return;
        }
        if (event.getMember() == null || !getSwimNodeId().equals(event.getMember().getNodeId())) {
            return;
        }

        long now = System.currentTimeMillis();
        if (now - lastReRegisterAttemptAtMs < minReRegisterIntervalMs) {
            log.debug("Skipping SR re-registration for node {} due to cooldown", getSwimNodeId());
            return;
        }
        lastReRegisterAttemptAtMs = now;

        log.info("Self-refutation detected for node {}. Triggering immediate SR re-registration.", getSwimNodeId());
        register();
    }

    private synchronized void register() {
        String nodeId = getSwimNodeId();
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                sendRegistration();
                log.info("Node {} registered successfully on attempt {}", nodeId, attempt);
                registered = true;
                return;
            } catch (Exception e) {
                log.warn("Registration attempt {}/{} failed for node {}: {}",
                        attempt, maxAttempts, nodeId, e.getMessage());
                if (attempt < maxAttempts && !waitBeforeRetry(nodeId)) {
                    return; // interrupted
                }
            }
        }
        log.error("Node {} failed to register after {} attempts. " +
                "Restart the container or check service-registry connectivity.", nodeId, maxAttempts);
    }

    /** Blocks for {@code retryDelayMs}. Returns false if interrupted. */
    private boolean waitBeforeRetry(String nodeId) {
        try {
            TimeUnit.MILLISECONDS.sleep(retryDelayMs);
            return true;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            log.warn("Registration retry interrupted for node {}", nodeId);
            return false;
        }
    }

    private void sendRegistration() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<NodeRegistrationRequest> entity = new HttpEntity<>(buildRequest(), headers);
        restTemplate.postForEntity(registryUrl + "/register", entity, Void.class);
    }

    private NodeRegistrationRequest buildRequest() {
        Member self = membershipList.getSelf();
        int incarnation = self != null ? self.getIncarnation() : 0;
        return new NodeRegistrationRequest(getSwimNodeId(), host, port, incarnation);
    }

    private String getSwimNodeId() {
        return swimConfig.getNodeId();
    }
}
