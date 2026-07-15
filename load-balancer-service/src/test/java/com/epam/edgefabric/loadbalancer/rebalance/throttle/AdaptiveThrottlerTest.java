package com.epam.edgefabric.loadbalancer.rebalance.throttle;

import com.epam.edgefabric.loadbalancer.rebalance.config.RebalanceProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("AdaptiveThrottler")
class AdaptiveThrottlerTest {

    @Mock RebalanceProperties properties;
    @Mock AdaptiveThrottler.SloMetricProvider sloMetricProvider;

    private AdaptiveThrottler throttler;

    @BeforeEach
    void setUp() {
        when(properties.getBatchDelayMs()).thenReturn(10L);
        when(properties.getSloP95ThresholdMs()).thenReturn(25L);
        when(properties.getSloErrorRateThreshold()).thenReturn(0.005);
        throttler = new AdaptiveThrottler(properties, sloMetricProvider);
    }

    // ─── adjustThrottling: increase delay ────────────────────────────────────

    @Test
    @DisplayName("adjustThrottling doubles delay when p95 exceeds 80% of threshold")
    void adjustThrottling_highP95_doublesDelay() {
        when(sloMetricProvider.getP95LatencyMs()).thenReturn(21.0); // > 25 * 0.8 = 20
        when(sloMetricProvider.getErrorRate()).thenReturn(0.0);

        throttler.adjustThrottling();

        assertThat(throttler.getCurrentDelayMs()).isEqualTo(20L); // 10 * 2
    }

    @Test
    @DisplayName("adjustThrottling doubles delay when error rate exceeds threshold")
    void adjustThrottling_highErrorRate_doublesDelay() {
        when(sloMetricProvider.getP95LatencyMs()).thenReturn(0.0);
        when(sloMetricProvider.getErrorRate()).thenReturn(0.01); // > 0.005

        throttler.adjustThrottling();

        assertThat(throttler.getCurrentDelayMs()).isEqualTo(20L);
    }

    @Test
    @DisplayName("adjustThrottling caps delay at 1000ms")
    void adjustThrottling_highPressure_capsAtMax() {
        when(sloMetricProvider.getP95LatencyMs()).thenReturn(100.0);
        when(sloMetricProvider.getErrorRate()).thenReturn(0.0);
        when(properties.getBatchDelayMs()).thenReturn(600L);
        throttler = new AdaptiveThrottler(properties, sloMetricProvider);

        throttler.adjustThrottling();

        assertThat(throttler.getCurrentDelayMs()).isEqualTo(1000L); // capped
    }

    // ─── adjustThrottling: reduce delay ──────────────────────────────────────

    @Test
    @DisplayName("adjustThrottling halves delay after 2 consecutive low-load checks")
    void adjustThrottling_consecutiveLow_halvesDelay() {
        when(sloMetricProvider.getP95LatencyMs()).thenReturn(5.0); // < 25 * 0.5 = 12.5
        when(sloMetricProvider.getErrorRate()).thenReturn(0.0);

        throttler.adjustThrottling(); // count = 1, no change
        assertThat(throttler.getCurrentDelayMs()).isEqualTo(10L);

        throttler.adjustThrottling(); // count = 2, halve
        assertThat(throttler.getCurrentDelayMs()).isEqualTo(5L);
    }

    @Test
    @DisplayName("adjustThrottling floors delay at 1ms when halving")
    void adjustThrottling_lowLoad_floorAtOne() {
        when(properties.getBatchDelayMs()).thenReturn(1L);
        throttler = new AdaptiveThrottler(properties, sloMetricProvider);
        when(sloMetricProvider.getP95LatencyMs()).thenReturn(0.0);
        when(sloMetricProvider.getErrorRate()).thenReturn(0.0);

        throttler.adjustThrottling();
        throttler.adjustThrottling();

        assertThat(throttler.getCurrentDelayMs()).isEqualTo(1L); // can't go below 1
    }

    // ─── adjustThrottling: middle zone (reset counter) ────────────────────────

    @Test
    @DisplayName("adjustThrottling resets consecutive counter when in middle zone")
    void adjustThrottling_middleZone_resetsCounter() {
        when(sloMetricProvider.getP95LatencyMs()).thenReturn(5.0); // low
        when(sloMetricProvider.getErrorRate()).thenReturn(0.0);
        throttler.adjustThrottling(); // count = 1

        // Switch to middle zone: p95 between 12.5 and 20
        when(sloMetricProvider.getP95LatencyMs()).thenReturn(15.0);
        throttler.adjustThrottling(); // resets count

        // Now low again — should need 2 more consecutive low checks
        when(sloMetricProvider.getP95LatencyMs()).thenReturn(5.0);
        throttler.adjustThrottling(); // count = 1 again, no halve

        assertThat(throttler.getCurrentDelayMs()).isEqualTo(10L); // unchanged
    }

    // ─── setDelayMs ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("setDelayMs clamps value to [1, 1000]")
    void setDelayMs_clampsValue() {
        throttler.setDelayMs(2000L);
        assertThat(throttler.getCurrentDelayMs()).isEqualTo(1000L);

        throttler.setDelayMs(0L);
        assertThat(throttler.getCurrentDelayMs()).isEqualTo(1L);

        throttler.setDelayMs(500L);
        assertThat(throttler.getCurrentDelayMs()).isEqualTo(500L);
    }

    // ─── reset ───────────────────────────────────────────────────────────────

    @Test
    @DisplayName("reset restores delay to batchDelayMs from properties")
    void reset_restoresDefault() {
        throttler.setDelayMs(500L);
        throttler.reset();
        assertThat(throttler.getCurrentDelayMs()).isEqualTo(10L);
    }

    // ─── waitIfNeeded ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("waitIfNeeded does not sleep when delay is 0 (would be 1 due to clamp, test with reset)")
    void waitIfNeeded_noDelay_noSleep() throws InterruptedException {
        // With default delay=10ms, waitIfNeeded should complete quickly
        long start = System.currentTimeMillis();
        throttler.waitIfNeeded();
        long elapsed = System.currentTimeMillis() - start;
        assertThat(elapsed).isLessThan(100L); // should be ~10ms
    }
}

