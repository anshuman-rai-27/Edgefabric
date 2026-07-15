package com.epam.edgefabric.loadbalancer.rebalance.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

@DisplayName("MicrometerSloMetricProvider")
class MicrometerSloMetricProviderTest {

    private MeterRegistry registry;
    private MicrometerSloMetricProvider provider;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        provider = new MicrometerSloMetricProvider(registry);
    }

    @Test
    @DisplayName("getP95LatencyMs returns 0.0 when no timer data recorded")
    void getP95LatencyMs_noData_returnsZero() {
        double p95 = provider.getP95LatencyMs();
        assertThat(p95).isCloseTo(0.0, within(0.001));
    }

    @Test
    @DisplayName("getErrorRate returns 0.0 when no calls recorded")
    void getErrorRate_noCallsRecorded_returnsZero() {
        double errorRate = provider.getErrorRate();
        assertThat(errorRate).isZero();
    }

    @Test
    @DisplayName("getErrorRate returns 0.0 when total calls exist but no errors")
    void getErrorRate_callsButNoErrors_returnsZero() {
        registry.counter("rebalance.node.call.total").increment(10);
        double errorRate = provider.getErrorRate();
        assertThat(errorRate).isZero();
    }

    @Test
    @DisplayName("getErrorRate returns correct ratio when errors and total are both non-zero")
    void getErrorRate_withErrorsAndTotal_returnsRatio() {
        registry.counter("rebalance.node.call.errors").increment(3);
        registry.counter("rebalance.node.call.total").increment(10);
        double errorRate = provider.getErrorRate();
        assertThat(errorRate).isCloseTo(0.3, within(0.001));
    }

    @Test
    @DisplayName("getErrorRate handles 100% error rate")
    void getErrorRate_allErrors_returnsOne() {
        registry.counter("rebalance.node.call.errors").increment(5);
        registry.counter("rebalance.node.call.total").increment(5);
        double errorRate = provider.getErrorRate();
        assertThat(errorRate).isCloseTo(1.0, within(0.001));
    }

    @Test
    @DisplayName("getP95LatencyMs returns 0.0 when no percentile snapshot available")
    void getP95LatencyMs_emptySnapshot_returnsZero() {
        // SimpleMeterRegistry does not store percentile histograms by default
        // so takeSnapshot().percentileValues() returns an empty array → returns 0.0
        assertThat(provider.getP95LatencyMs()).isZero();
    }

    @Test
    @DisplayName("getErrorRate with only errors and zero total returns 0.0 (guard against division)")
    void getErrorRate_errorsWithZeroTotal_returnsZero() {
        // errors incremented but total counter is still at 0 — should return 0.0
        registry.counter("rebalance.node.call.errors").increment(2);
        // total is NOT incremented
        double errorRate = provider.getErrorRate();
        assertThat(errorRate).isZero();
    }
}

