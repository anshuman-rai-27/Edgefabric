package com.epam.edgefabric.loadbalancer.service;

import com.epam.edgefabric.common.model.CacheHeaders;
import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.common.model.CacheWriteResult;
import com.epam.edgefabric.common.model.StoredValue;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.Optional;


@Slf4j
@Component
public class RestCacheNodeClient implements CacheNodeClient {

    static final String CORRELATION_ID_HEADER = "X-Correlation-ID";
    private static final String MDC_CORRELATION_KEY = "correlationId";
    private static final String DEFAULT_CONTENT_TYPE = MediaType.APPLICATION_OCTET_STREAM_VALUE;
    private static final String TIMER_NODE_CALL = "lb_node_call_duration_seconds";

    private final RestTemplate restTemplate;
    private final String cachePath;
    private final MeterRegistry meterRegistry;

    public RestCacheNodeClient(RestTemplate restTemplate,
                               @Value("${cache.path:/cache/}") String cachePath,
                               MeterRegistry meterRegistry) {
        this.restTemplate = restTemplate;
        this.cachePath = cachePath;
        this.meterRegistry = meterRegistry;
    }

    @Override
    public Optional<StoredValue> read(CacheNode node, String key) {
        Timer.Sample sample = Timer.start(meterRegistry);
        String outcome = "success";
        try {
            ResponseEntity<byte[]> response = restTemplate.exchange(
                    buildUrl(node, key), HttpMethod.GET,
                    new HttpEntity<>(buildCorrelationHeaders()), byte[].class);

            if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                return Optional.of(StoredValue.builder()
                        .data(response.getBody())
                        .contentType(parseContentType(response.getHeaders()))
                        .version(parseVersion(response.getHeaders()))
                        .build());
            }
            return Optional.empty();

        } catch (org.springframework.web.client.HttpClientErrorException.NotFound e) {
            return Optional.empty();


        } catch (org.springframework.web.client.HttpClientErrorException e) {
            log.warn("Client error reading from node {}: {} {}", node.getNodeId(),
                    e.getStatusCode(), e.getMessage());
            return Optional.empty();
        }  catch (RestClientException e) {
            outcome = e instanceof ResourceAccessException ? "timeout" : "failure";
            log.warn("Read failed for node {} (unreachable): {}", node.getNodeId(), e.getMessage());
            throw e;

        } finally {
            sample.stop(meterRegistry.timer(TIMER_NODE_CALL, "outcome", outcome));
        }
    }

    @Override
    public Optional<CacheWriteResult> write(CacheNode node, String key, StoredValue value) {
        Timer.Sample sample = Timer.start(meterRegistry);
        String outcome = "success";
        try {
            HttpEntity<byte[]> request = new HttpEntity<>(value.getData(), buildWriteHeaders(value));

            ResponseEntity<Void> response = restTemplate.exchange(
                    buildUrl(node, key), HttpMethod.PUT, request, Void.class);

            if (response.getStatusCode() == HttpStatus.CREATED) {
                return Optional.of(CacheWriteResult.CREATED);
            }
            if (response.getStatusCode().is2xxSuccessful()) {
                return Optional.of(CacheWriteResult.UPDATED);
            }
            return Optional.empty();

        } catch (RestClientException e) {
            outcome = e instanceof ResourceAccessException ? "timeout" : "failure";
            log.warn("Write failed for node {}: {}", node.getNodeId(), e.getMessage());
            return Optional.empty();

        } finally {
            sample.stop(meterRegistry.timer(TIMER_NODE_CALL, "outcome", outcome));
        }
    }

    private HttpHeaders buildCorrelationHeaders() {
        HttpHeaders headers = new HttpHeaders();
        String correlationId = MDC.get(MDC_CORRELATION_KEY);
        if (correlationId != null) {
            headers.set(CORRELATION_ID_HEADER, correlationId);
        }
        return headers;
    }

    private HttpHeaders buildWriteHeaders(StoredValue value) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(resolveContentType(value)));
        headers.set(CacheHeaders.VERSION, String.valueOf(value.getVersion()));
        if (value.getTtl() != null) {
            headers.set(CacheHeaders.EXPIRES, String.valueOf(value.getTtl()));
        }
        String correlationId = MDC.get(MDC_CORRELATION_KEY);
        if (correlationId != null) {
            headers.set(CORRELATION_ID_HEADER, correlationId);
        }
        return headers;
    }

    private String buildUrl(CacheNode node, String key) {
        return node.getBaseUrl() + cachePath + key;
    }

    private long parseVersion(HttpHeaders headers) {
        String versionHeader = headers.getFirst(CacheHeaders.VERSION);
        if (versionHeader != null) {
            try {
                return Long.parseLong(versionHeader);
            } catch (NumberFormatException e) {
                log.warn("Invalid version header: {}", versionHeader);
            }
        }
        return 0L;
    }

    private String parseContentType(HttpHeaders headers) {
        MediaType contentType = headers.getContentType();
        return contentType != null ? contentType.toString() : DEFAULT_CONTENT_TYPE;
    }

    private String resolveContentType(StoredValue value) {
        return value.getContentType() != null ? value.getContentType() : DEFAULT_CONTENT_TYPE;
    }
}
