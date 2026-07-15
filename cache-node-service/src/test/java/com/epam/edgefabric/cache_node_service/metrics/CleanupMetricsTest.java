package com.epam.edgefabric.cache_node_service.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

@DisplayName("CleanupMetrics")
class CleanupMetricsTest {

    private MeterRegistry registry;
    private CleanupMetrics metrics;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        metrics = new CleanupMetrics(registry);
    }

    @Test
    @DisplayName("keys removed counter starts at zero")
    void keysRemovedCounterStartsAtZero() {
        assertThat(metrics.getKeysRemovedCount()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("recordSweep accumulates keys removed counter across sweeps")
    void keysRemovedAccumulatesAcrossSweeps() {
        metrics.recordSweep(100, 1000);
        metrics.recordSweep(50, 900);

        assertThat(metrics.getKeysRemovedCount()).isEqualTo(150.0);
    }

    @Test
    @DisplayName("movement ratio gauge reflects last sweep only")
    void movementRatioReflectsLastSweep() {
        metrics.recordSweep(100, 1000); // 10%
        assertThat(metrics.getLastMovementRatio()).isCloseTo(0.10, within(0.001));

        metrics.recordSweep(200, 4000); // 5% — overwrites previous
        assertThat(metrics.getLastMovementRatio()).isCloseTo(0.05, within(0.001));
    }

    @Test
    @DisplayName("movement ratio is 0.0 when totalBefore is zero (avoids divide-by-zero)")
    void movementRatioZeroWhenStoreEmpty() {
        metrics.recordSweep(0, 0);
        assertThat(metrics.getLastMovementRatio()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("movement ratio for AC boundary: exactly 10% of keys removed")
    void movementRatioAtAcBoundary() {
        metrics.recordSweep(500, 5000); // exactly 10%
        assertThat(metrics.getLastMovementRatio()).isCloseTo(0.10, within(0.0001));
    }

    @Test
    @DisplayName("movement ratio exceeds AC boundary: above 10%")
    void movementRatioAboveAcBoundary() {
        metrics.recordSweep(600, 5000); // 12% — would violate AC
        assertThat(metrics.getLastMovementRatio()).isGreaterThan(0.10);
    }

    @Test
    @DisplayName("metrics are registered in the MeterRegistry with correct names")
    void metricsRegisteredWithCorrectNames() {
        assertThat(registry.find("rebalance.cleanup.keys.removed").counter())
                .as("keys removed counter should be registered")
                .isNotNull();
        assertThat(registry.find("rebalance.cleanup.key.movement.ratio").gauge())
                .as("key movement ratio gauge should be registered")
                .isNotNull();
    }
}
