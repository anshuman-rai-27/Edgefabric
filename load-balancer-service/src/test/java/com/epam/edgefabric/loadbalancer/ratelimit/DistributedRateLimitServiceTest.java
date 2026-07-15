package com.epam.edgefabric.loadbalancer.ratelimit;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DistributedRateLimitServiceTest {

    private DistributedRateLimitService service;
    private RateLimitStore store;
    private RateLimitProperties properties;
    private MeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        store = new RateLimitStore();
        properties = new RateLimitProperties();
        properties.setWriteRequestsPerMinute(100);
        properties.setReadRequestsPerMinute(500);
        properties.setGlobalRequestsPerSecond(5000);
        properties.setInstanceId("lb-test");
        properties.setInstanceCount(2);
        properties.setPeerStaleThresholdMs(10000);

        meterRegistry = new SimpleMeterRegistry();
        RateLimitMetrics metrics = new RateLimitMetrics(meterRegistry);
        service = new DistributedRateLimitService(store, properties, metrics);
    }

    @Test
    @DisplayName("Should allow request when under per-client write limit")
    void shouldAllowWhenUnderWriteLimit() {
        RateLimitDecision decision = service.checkRateLimit("client-1", OperationType.WRITE);
        assertThat(decision.isAllowed()).isTrue();
    }

    @Test
    @DisplayName("Should allow request when under per-client read limit")
    void shouldAllowWhenUnderReadLimit() {
        RateLimitDecision decision = service.checkRateLimit("client-1", OperationType.READ);
        assertThat(decision.isAllowed()).isTrue();
    }

    @Test
    @DisplayName("Should reject when per-client write limit is exhausted locally")
    void shouldRejectWhenWriteLimitExhausted() {
        properties.setWriteRequestsPerMinute(10);

        for (int i = 0; i < 10; i++) {
            RateLimitDecision decision = service.checkRateLimit("client-1", OperationType.WRITE);
            assertThat(decision.isAllowed()).isTrue();
        }

        // 11th request should be rejected
        RateLimitDecision decision = service.checkRateLimit("client-1", OperationType.WRITE);
        assertThat(decision.isAllowed()).isFalse();
        assertThat(decision.getReason()).isEqualTo("per_client");
        assertThat(decision.getRetryAfterSeconds()).isPositive();
    }

    @Test
    @DisplayName("Should reject when per-client read limit is exhausted locally")
    void shouldRejectWhenReadLimitExhausted() {
        properties.setReadRequestsPerMinute(5);

        for (int i = 0; i < 5; i++) {
            RateLimitDecision decision = service.checkRateLimit("client-1", OperationType.READ);
            assertThat(decision.isAllowed()).isTrue();
        }

        RateLimitDecision decision = service.checkRateLimit("client-1", OperationType.READ);
        assertThat(decision.isAllowed()).isFalse();
        assertThat(decision.getReason()).isEqualTo("per_client");
    }

    @Test
    @DisplayName("Should reject when global cap is exceeded")
    void shouldRejectWhenGlobalCapExceeded() {
        properties.setGlobalRequestsPerSecond(5);

        for (int i = 0; i < 5; i++) {
            service.checkRateLimit("client-" + i, OperationType.READ);
        }

        RateLimitDecision decision = service.checkRateLimit("client-new", OperationType.READ);
        assertThat(decision.isAllowed()).isFalse();
        assertThat(decision.getReason()).isEqualTo("global_cap");
    }

    @Test
    @DisplayName("Should aggregate peer counts for per-client limit")
    void shouldAggregatePeerCountsForClientLimit() {
        properties.setWriteRequestsPerMinute(100);

        // Simulate peer reporting 95 writes for client-1
        Map<String, RateLimitSyncPayload.ClientCounters> peerClientCounters = new HashMap<>();
        peerClientCounters.put("client-1", RateLimitSyncPayload.ClientCounters.builder()
                .writePrevCount(0)
                .writeCurrCount(95)
                .readPrevCount(0)
                .readCurrCount(0)
                .build());

        RateLimitStore.PeerState peerState = new RateLimitStore.PeerState(
                System.currentTimeMillis(),
                peerClientCounters,
                0, 0,
                System.currentTimeMillis() - (System.currentTimeMillis() % 1000),
                System.currentTimeMillis() - (System.currentTimeMillis() % 60000)
        );
        store.updatePeerState("lb-2", peerState);

        // With peer at 95, local should only allow a few more
        for (int i = 0; i < 5; i++) {
            service.checkRateLimit("client-1", OperationType.WRITE);
        }

        // Should be rejected now (95 from peer + 5 local = 100)
        RateLimitDecision decision = service.checkRateLimit("client-1", OperationType.WRITE);
        assertThat(decision.isAllowed()).isFalse();
        assertThat(decision.getReason()).isEqualTo("per_client");
    }

    @Test
    @DisplayName("Should ignore stale peer data")
    void shouldIgnoreStalePeerData() {
        properties.setWriteRequestsPerMinute(100);
        properties.setPeerStaleThresholdMs(5000);

        // Simulate stale peer (timestamp 20 seconds ago)
        Map<String, RateLimitSyncPayload.ClientCounters> peerClientCounters = new HashMap<>();
        peerClientCounters.put("client-1", RateLimitSyncPayload.ClientCounters.builder()
                .writePrevCount(0)
                .writeCurrCount(99)
                .readPrevCount(0)
                .readCurrCount(0)
                .build());

        RateLimitStore.PeerState stalePeer = new RateLimitStore.PeerState(
                System.currentTimeMillis() - 20_000L, // 20s stale
                peerClientCounters,
                0, 0,
                System.currentTimeMillis() - 20_000L,
                System.currentTimeMillis() - 20_000L
        );
        store.updatePeerState("lb-stale", stalePeer);

        // Should still allow because peer is stale
        RateLimitDecision decision = service.checkRateLimit("client-1", OperationType.WRITE);
        assertThat(decision.isAllowed()).isTrue();
    }

    @Test
    @DisplayName("Should track different clients independently")
    void shouldTrackClientsIndependently() {
        properties.setWriteRequestsPerMinute(5);

        // Exhaust client-1
        for (int i = 0; i < 5; i++) {
            service.checkRateLimit("client-1", OperationType.WRITE);
        }

        // client-2 should still be allowed
        RateLimitDecision decision = service.checkRateLimit("client-2", OperationType.WRITE);
        assertThat(decision.isAllowed()).isTrue();
    }

    @Test
    @DisplayName("Should increment Prometheus counter on rejection")
    void shouldIncrementMetricsOnRejection() {
        properties.setWriteRequestsPerMinute(1);

        service.checkRateLimit("client-1", OperationType.WRITE); // allowed
        service.checkRateLimit("client-1", OperationType.WRITE); // rejected

        double count = meterRegistry.get("lb_rate_limit_exceeded_total")
                .tag("clientId", "client-1")
                .tag("operation", "write")
                .tag("reason", "per_client")
                .counter()
                .count();
        assertThat(count).isEqualTo(1.0);
    }
}

