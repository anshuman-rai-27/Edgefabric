package com.epam.edgefabric.loadbalancer.service;

import com.epam.edgefabric.common.model.CacheHeaders;
import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.common.model.CacheWriteResult;
import com.epam.edgefabric.common.model.StoredValue;
import com.epam.edgefabric.loadbalancer.strategy.NodeSelectionStrategy;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Verifies that Micrometer timers are registered and record observations
 * for lb_operation_duration_seconds and lb_node_call_duration_seconds.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Load Balancer Latency Timer Tests")
class LbLatencyTimerTest {

    @Mock private NodeSelectionStrategy nodeSelectionStrategy;
    @Mock private ReadRepairService readRepairService;
    @Mock private CacheNodeClient cacheNodeClient;
    @Mock private RestTemplate restTemplate;

    private SimpleMeterRegistry registry;
    private ConsistentHashLoadBalancer loadBalancer;
    private RestCacheNodeClient restClient;

    private static final String KEY = "client:space:key";
    private static final CacheNode NODE = new CacheNode("n1", "localhost", 8081);

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        loadBalancer = new ConsistentHashLoadBalancer(
                nodeSelectionStrategy, readRepairService, cacheNodeClient, 60000L,
                Runnable::run, registry);
        restClient = new RestCacheNodeClient(restTemplate, "/cache/", registry);
    }

    // ── ConsistentHashLoadBalancer ──────────────────────────────────────

    @Test
    @DisplayName("lb_operation_duration_seconds read timer is registered on startup")
    void readTimer_shouldBeRegistered() {
        Timer timer = registry.find("lb_operation_duration_seconds")
                .tag("operation", "read").timer();
        assertThat(timer).isNotNull();
    }

    @Test
    @DisplayName("lb_operation_duration_seconds write timer is registered on startup")
    void writeTimer_shouldBeRegistered() {
        Timer timer = registry.find("lb_operation_duration_seconds")
                .tag("operation", "write").timer();
        assertThat(timer).isNotNull();
    }

    @Test
    @DisplayName("read() records one observation on success")
    void read_shouldRecordTimerObservation() {
        StoredValue val = StoredValue.builder().data("x".getBytes()).contentType("text/plain").version(1L).build();
        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(NODE));
        when(cacheNodeClient.read(NODE, KEY)).thenReturn(Optional.of(val));

        loadBalancer.read(KEY);

        Timer timer = registry.find("lb_operation_duration_seconds").tag("operation", "read").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("write() records one observation on success")
    void write_shouldRecordTimerObservation() {
        StoredValue val = StoredValue.builder().data("x".getBytes()).contentType("text/plain").build();
        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(NODE));
        when(cacheNodeClient.write(eq(NODE), eq(KEY), any())).thenReturn(Optional.of(CacheWriteResult.CREATED));

        loadBalancer.write(KEY, val);

        Timer timer = registry.find("lb_operation_duration_seconds").tag("operation", "write").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("read() still records timer when ServiceUnavailableException is thrown")
    void read_shouldRecordTimer_evenOnException() {
        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of());

        try {
            loadBalancer.read(KEY);
        } catch (Exception ignored) {
            // expected
        }

        Timer timer = registry.find("lb_operation_duration_seconds").tag("operation", "read").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("write() still records timer when ServiceUnavailableException is thrown")
    void write_shouldRecordTimer_evenOnException() {
        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of());

        StoredValue val = StoredValue.builder().data("x".getBytes()).contentType("text/plain").build();
        try {
            loadBalancer.write(KEY, val);
        } catch (Exception ignored) {
            // expected
        }

        Timer timer = registry.find("lb_operation_duration_seconds").tag("operation", "write").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("multiple reads accumulate timer count")
    void read_multipleInvocations_accumulateCount() {
        StoredValue val = StoredValue.builder().data("x".getBytes()).contentType("text/plain").version(1L).build();
        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(NODE));
        when(cacheNodeClient.read(NODE, KEY)).thenReturn(Optional.of(val));

        loadBalancer.read(KEY);
        loadBalancer.read(KEY);
        loadBalancer.read(KEY);

        Timer timer = registry.find("lb_operation_duration_seconds").tag("operation", "read").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(3);
    }

    // ── RestCacheNodeClient ─────────────────────────────────────────────

    @Test
    @DisplayName("lb_node_call_duration_seconds timer is recorded after a node call")
    void nodeCallTimer_shouldBeRegisteredAfterCall() {
        org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
        headers.setContentType(org.springframework.http.MediaType.TEXT_PLAIN);
        headers.set(com.epam.edgefabric.common.model.CacheHeaders.VERSION, "1");

        when(restTemplate.exchange(anyString(), eq(org.springframework.http.HttpMethod.GET),
                any(), eq(byte[].class)))
                .thenReturn(new ResponseEntity<>("data".getBytes(), headers, HttpStatus.OK));

        restClient.read(NODE, "test-key");

        Timer timer = registry.find("lb_node_call_duration_seconds").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("RestCacheNodeClient.read() records node call timer with outcome=success")
    void nodeClientRead_shouldRecordTimer() {
        org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
        headers.setContentType(org.springframework.http.MediaType.TEXT_PLAIN);
        headers.set(CacheHeaders.VERSION, "1");

        when(restTemplate.exchange(anyString(), eq(org.springframework.http.HttpMethod.GET),
                any(), eq(byte[].class)))
                .thenReturn(new ResponseEntity<>("data".getBytes(), headers, HttpStatus.OK));

        restClient.read(NODE, "test-key");

        Timer timer = registry.find("lb_node_call_duration_seconds").tag("outcome", "success").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("RestCacheNodeClient.write() records node call timer")
    void nodeClientWrite_shouldRecordTimer() {
        StoredValue val = StoredValue.builder().data("x".getBytes()).contentType("text/plain").version(1L).build();

        when(restTemplate.exchange(anyString(), eq(org.springframework.http.HttpMethod.PUT),
                any(), eq(Void.class)))
                .thenReturn(new ResponseEntity<>(HttpStatus.CREATED));

        restClient.write(NODE, "test-key", val);

        Timer timer = registry.find("lb_node_call_duration_seconds").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("node call timer records even when write throws RestClientException")
    void nodeClientWrite_shouldRecordTimer_onException() {
        StoredValue val = StoredValue.builder().data("x".getBytes()).contentType("text/plain").version(1L).build();

        when(restTemplate.exchange(anyString(), eq(org.springframework.http.HttpMethod.PUT),
                any(), eq(Void.class)))
                .thenThrow(new org.springframework.web.client.RestClientException("connection refused"));

        restClient.write(NODE, "test-key", val);

        Timer timer = registry.find("lb_node_call_duration_seconds").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("read and write timers are separate metrics with distinct tags")
    void readAndWriteTimers_shouldHaveDistinctTags() {
        StoredValue val = StoredValue.builder().data("x".getBytes()).contentType("text/plain").version(1L).build();
        when(nodeSelectionStrategy.selectNodes(KEY)).thenReturn(List.of(NODE));
        when(cacheNodeClient.read(NODE, KEY)).thenReturn(Optional.of(val));
        when(cacheNodeClient.write(eq(NODE), eq(KEY), any())).thenReturn(Optional.of(CacheWriteResult.UPDATED));

        loadBalancer.read(KEY);
        loadBalancer.write(KEY, val);

        Timer readTimer = registry.find("lb_operation_duration_seconds").tag("operation", "read").timer();
        Timer writeTimer = registry.find("lb_operation_duration_seconds").tag("operation", "write").timer();

        assertThat(readTimer.count()).isEqualTo(1);
        assertThat(writeTimer.count()).isEqualTo(1);
    }
}
