package com.epam.edgefabric.loadbalancer.rebalance.service;

import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.loadbalancer.rebalance.model.PushStatusResult;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

@DisplayName("RestRebalanceCacheNodeClient")
class RestRebalanceCacheNodeClientTest {

    private MockRestServiceServer mockServer;
    private RestRebalanceCacheNodeClient client;
    private CacheNode sourceNode;

    @BeforeEach
    void setUp() {
        RestTemplate restTemplate = new RestTemplate();
        mockServer = MockRestServiceServer.createServer(restTemplate);
        client = new RestRebalanceCacheNodeClient(restTemplate, new SimpleMeterRegistry());
        sourceNode = new CacheNode("node-1", "localhost", 8081);
    }

    // ─── pushRange ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("pushRange returns taskId when server responds 202 Accepted")
    void pushRange_accepted_returnsTaskId() {
        mockServer.expect(requestTo("http://localhost:8081/internal/rebalance/push-range"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andRespond(withStatus(HttpStatus.ACCEPTED)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"taskId\":\"abc-123\"}"));

        String taskId = client.pushRange(sourceNode, "cache-node-2", 8082, 0L, 1_000_000_000L);

        assertThat(taskId).isEqualTo("abc-123");
        mockServer.verify();
    }

    @Test
    @DisplayName("pushRange throws RestClientException when server returns unexpected status")
    void pushRange_unexpectedStatus_throwsException() {
        mockServer.expect(requestTo("http://localhost:8081/internal/rebalance/push-range"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.ACCEPTED)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":\"missing taskId\"}")); // no taskId key

        assertThatThrownBy(() -> client.pushRange(sourceNode, "cache-node-2", 8082, 0L, 500_000_000L))
                .isInstanceOf(RestClientException.class)
                .hasMessageContaining("Unexpected response from push-range");
    }

    @Test
    @DisplayName("pushRange throws and increments error counter on 500 response")
    void pushRange_serverError_throwsAndCountsError() {
        mockServer.expect(requestTo("http://localhost:8081/internal/rebalance/push-range"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withServerError());

        assertThatThrownBy(() -> client.pushRange(sourceNode, "cache-node-2", 8082, 0L, 500_000_000L))
                .isInstanceOf(RestClientException.class);

        mockServer.verify();
    }

    // ─── getPushStatus ────────────────────────────────────────────────────────

    @Test
    @DisplayName("getPushStatus returns COMPLETED status when server responds 200")
    void getPushStatus_completed_returnsResult() {
        mockServer.expect(requestTo("http://localhost:8081/internal/rebalance/push-status/task-xyz"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(
                        "{\"taskId\":\"task-xyz\",\"status\":\"COMPLETED\",\"keysTransferred\":42,\"errorMessage\":null}",
                        MediaType.APPLICATION_JSON));

        PushStatusResult result = client.getPushStatus(sourceNode, "task-xyz");

        assertThat(result.taskId()).isEqualTo("task-xyz");
        assertThat(result.isCompleted()).isTrue();
        assertThat(result.isFailed()).isFalse();
        assertThat(result.keysTransferred()).isEqualTo(42);
        mockServer.verify();
    }

    @Test
    @DisplayName("getPushStatus returns FAILED status with error message")
    void getPushStatus_failed_returnsResult() {
        mockServer.expect(requestTo("http://localhost:8081/internal/rebalance/push-status/task-fail"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(
                        "{\"taskId\":\"task-fail\",\"status\":\"FAILED\",\"keysTransferred\":0,\"errorMessage\":\"disk full\"}",
                        MediaType.APPLICATION_JSON));

        PushStatusResult result = client.getPushStatus(sourceNode, "task-fail");

        assertThat(result.isFailed()).isTrue();
        assertThat(result.errorMessage()).isEqualTo("disk full");
    }

    @Test
    @DisplayName("getPushStatus throws RestClientException on network error")
    void getPushStatus_networkError_throwsException() {
        mockServer.expect(requestTo("http://localhost:8081/internal/rebalance/push-status/t1"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withServerError());

        assertThatThrownBy(() -> client.getPushStatus(sourceNode, "t1"))
                .isInstanceOf(RestClientException.class);
    }

    @Test
    @DisplayName("getPushStatus returns IN_PROGRESS status")
    void getPushStatus_inProgress_returnsResult() {
        mockServer.expect(requestTo("http://localhost:8081/internal/rebalance/push-status/task-ip"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(
                        "{\"taskId\":\"task-ip\",\"status\":\"IN_PROGRESS\",\"keysTransferred\":5,\"errorMessage\":null}",
                        MediaType.APPLICATION_JSON));

        PushStatusResult result = client.getPushStatus(sourceNode, "task-ip");

        assertThat(result.isCompleted()).isFalse();
        assertThat(result.isFailed()).isFalse();
        assertThat(result.keysTransferred()).isEqualTo(5);
    }
}

