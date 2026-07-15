package com.epam.edgefabric.loadbalancer.rebalance.service;

import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.loadbalancer.rebalance.model.PushStatusResult;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.Map;

/**
 * REST implementation of {@link RebalanceCacheNodeClient} using the coordinator-only pattern.
 * Sends push-range commands to cache nodes and polls for completion status.
 * No cache data bytes pass through this client.
 */
@Slf4j
@Component
public class RestRebalanceCacheNodeClient implements RebalanceCacheNodeClient {

    private final RestTemplate restTemplate;
    private final Timer nodeCallTimer;
    private final Counter callTotal;
    private final Counter callErrors;

    public RestRebalanceCacheNodeClient(RestTemplate restTemplate, MeterRegistry meterRegistry) {
        this.restTemplate = restTemplate;
        this.nodeCallTimer = meterRegistry.timer("rebalance.node.call.duration");
        this.callTotal = meterRegistry.counter("rebalance.node.call.total");
        this.callErrors = meterRegistry.counter("rebalance.node.call.errors");
    }

    @Override
    public String pushRange(CacheNode source, String targetHost, int targetPort,
                            long rangeStart, long rangeEnd) {
        Timer.Sample sample = Timer.start();
        callTotal.increment();
        try {
            String url = source.getBaseUrl() + "/internal/rebalance/push-range";
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            Map<String, Object> body = Map.of(
                    "targetHost", targetHost,
                    "targetPort", targetPort,
                    "rangeStart", rangeStart,
                    "rangeEnd", rangeEnd
            );
            HttpEntity<Map<String, Object>> request = new HttpEntity<>(body, headers);

            @SuppressWarnings("unchecked")
            ResponseEntity<Map<String, String>> response = restTemplate.exchange(
                    url, HttpMethod.POST, request,
                    (Class<Map<String, String>>) (Class<?>) Map.class);

            if (response.getStatusCode() == HttpStatus.ACCEPTED
                    && response.getBody() != null
                    && response.getBody().containsKey("taskId")) {
                String taskId = response.getBody().get("taskId");
                log.info("Push-range accepted by {}: taskId={}", source.getNodeId(), taskId);
                return taskId;
            }
            throw new RestClientException("Unexpected response from push-range on " + source.getNodeId()
                    + ": " + response.getStatusCode());
        } catch (RestClientException e) {
            callErrors.increment();
            log.error("push-range failed on node {}: {}", source.getNodeId(), e.getMessage());
            throw e;
        } finally {
            sample.stop(nodeCallTimer);
        }
    }

    @Override
    public PushStatusResult getPushStatus(CacheNode source, String taskId) {
        Timer.Sample sample = Timer.start();
        callTotal.increment();
        try {
            String url = source.getBaseUrl() + "/internal/rebalance/push-status/" + taskId;
            ResponseEntity<PushStatusResult> response = restTemplate.exchange(
                    url, HttpMethod.GET, null, PushStatusResult.class);

            if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                return response.getBody();
            }
            throw new RestClientException("Null or error response from push-status on "
                    + source.getNodeId() + " for taskId=" + taskId);
        } catch (RestClientException e) {
            callErrors.increment();
            log.warn("push-status poll failed for node {} taskId={}: {}",
                    source.getNodeId(), taskId, e.getMessage());
            throw e;
        } finally {
            sample.stop(nodeCallTimer);
        }
    }
}

