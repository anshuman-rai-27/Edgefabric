package com.epam.edgefabric.cache_node_service.service;

import com.epam.edgefabric.cache_node_service.swim.event.MembershipEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;


@Component
public class ServiceRegistryNotifier {

    private static final Logger log = LoggerFactory.getLogger(ServiceRegistryNotifier.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final RestTemplate restTemplate;

    @Value("${registry.url}")
    private String registryUrl;

    @Value("${registry.notification.retry.max-attempts:3}")
    private int maxRetryAttempts;

    @Value("${registry.notification.retry.delay:2000}")
    private long retryDelayMs;

    public ServiceRegistryNotifier(RestTemplate restTemplate) {
        this.restTemplate = restTemplate;
    }

    @Async
    @EventListener
    public void onMemberDead(MembershipEvent event) {
        if (event.getEventType() != MembershipEvent.EventType.MEMBER_DEAD
                && event.getEventType() != MembershipEvent.EventType.MEMBER_LEFT) {
            return;
        }

        if (event.getMember() == null) {
            log.warn("Received {} event with null member; skipping SR notification", event.getEventType());
            return;
        }

        String deadNodeId = event.getMember().getNodeId();
        int deadNodeIncarnation = event.getMember().getIncarnation();

        log.warn("Node {} reported as {}. Notifying service registry for deregistration.",
                deadNodeId, event.getEventType());

        notifyServiceRegistryWithRetry(deadNodeId, deadNodeIncarnation);
    }

    private void notifyServiceRegistryWithRetry(String nodeId, int incarnation) {
        int attempt = 1;
        long delay = retryDelayMs;

        while (attempt <= maxRetryAttempts) {
            try {
                // Try with the SWIM-known incarnation first, then +1 to cover the case
                // where the node refuted a SUSPECT (bumping SR's incarnation) before dying,
                // but the updated incarnation wasn't fully propagated via SWIM gossip.
                for (int inc = incarnation; inc <= incarnation + 1; inc++) {
                    if (notifyServiceRegistry(nodeId, inc)) {
                        log.info("Successfully notified service registry about dead node: {} (incarnation={})", nodeId, inc);
                        return;
                    }
                    log.warn("Node {} not confirmed removed from SR with incarnation={} — trying {}",
                            nodeId, inc, inc + 1);
                }
                // Both incarnations tried and node still not removed — fall through to backoff

            } catch (RestClientException e) {
                log.warn("Failed to notify service registry about dead node {} (attempt {}/{}): {}",
                        nodeId, attempt, maxRetryAttempts, e.getMessage());

                if (attempt == maxRetryAttempts) {
                    log.error("Exhausted all retry attempts for notifying service registry about dead node: {}. " +
                            "Node may remain registered until TTL expires.", nodeId);
                    return;
                }
            }

            try {
                long jitter = SECURE_RANDOM.nextLong(1000);
                TimeUnit.MILLISECONDS.sleep(delay + jitter);
                delay *= 2;
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                log.warn("Interrupted while waiting to retry service registry notification for node: {}", nodeId);
                return;
            }
            attempt++;
        }

        log.error("Exhausted all retry attempts for notifying service registry about dead node: {}. " +
                "Node may remain registered until TTL expires.", nodeId);
    }

    private boolean notifyServiceRegistry(String nodeId, int incarnation) throws RestClientException {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        HttpEntity<List<Map<String, Object>>> entity =
                new HttpEntity<>(List.of(Map.of("nodeId", nodeId, "incarnation", incarnation)), headers);

        String deregisterUrl = registryUrl + "/deregister";

        @SuppressWarnings("unchecked")
        Map<String, List<String>> response = restTemplate.exchange(
                deregisterUrl,
                HttpMethod.DELETE,
                entity,
                Map.class).getBody();

        if (response != null && response.containsKey("removed")) {
            List<String> removedNodes = response.get("removed");
            if (removedNodes.contains(nodeId)) {
                log.debug("Service registry confirmed removal of dead node: {}", nodeId);
                return true;
            }
        }
        return false;
    }
}