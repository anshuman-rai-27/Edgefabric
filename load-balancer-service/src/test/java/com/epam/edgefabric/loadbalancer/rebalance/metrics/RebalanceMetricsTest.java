package com.epam.edgefabric.loadbalancer.rebalance.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

@DisplayName("RebalanceMetrics")
class RebalanceMetricsTest {

    private RebalanceMetrics metrics;

    @BeforeEach
    void setUp() {
        metrics = new RebalanceMetrics(new SimpleMeterRegistry());
    }

    @Test
    @DisplayName("initial state: all counters and progress are zero")
    void initialState() {
        assertThat(metrics.getKeysMigratedCount()).isZero();
        assertThat(metrics.getBatchFailuresCount()).isZero();
        assertThat(metrics.getProgress()).isZero();
    }

    @Test
    @DisplayName("recordKeysMigrated increments counter by given count")
    void recordKeysMigrated_incrementsCounter() {
        metrics.recordKeysMigrated(10);
        metrics.recordKeysMigrated(5);
        assertThat(metrics.getKeysMigratedCount()).isCloseTo(15.0, within(0.001));
    }

    @Test
    @DisplayName("recordBatchFailure increments failure counter")
    void recordBatchFailure_incrementsCounter() {
        metrics.recordBatchFailure();
        metrics.recordBatchFailure();
        assertThat(metrics.getBatchFailuresCount()).isCloseTo(2.0, within(0.001));
    }

    @Test
    @DisplayName("updateProgress sets progress value between 0 and 1")
    void updateProgress_setsValue() {
        metrics.updateProgress(0.75);
        assertThat(metrics.getProgress()).isCloseTo(0.75, within(0.001));
    }

    @Test
    @DisplayName("updateProgress clamps value above 1.0 to 1.0")
    void updateProgress_clampsAboveOne() {
        metrics.updateProgress(1.5);
        assertThat(metrics.getProgress()).isCloseTo(1.0, within(0.001));
    }

    @Test
    @DisplayName("updateProgress clamps value below 0.0 to 0.0")
    void updateProgress_clampsBelowZero() {
        metrics.updateProgress(-0.5);
        assertThat(metrics.getProgress()).isCloseTo(0.0, within(0.001));
    }

    @Test
    @DisplayName("resetProgress sets progress back to zero")
    void resetProgress_setsZero() {
        metrics.updateProgress(0.9);
        metrics.resetProgress();
        assertThat(metrics.getProgress()).isZero();
    }

    @Test
    @DisplayName("updateProgress with exactly 0.0 stays at zero")
    void updateProgress_exactlyZero() {
        metrics.updateProgress(0.0);
        assertThat(metrics.getProgress()).isZero();
    }

    @Test
    @DisplayName("updateProgress with exactly 1.0 stays at one")
    void updateProgress_exactlyOne() {
        metrics.updateProgress(1.0);
        assertThat(metrics.getProgress()).isCloseTo(1.0, within(0.001));
    }

    @Test
    @DisplayName("recordKeysMigrated with zero does not increment")
    void recordKeysMigrated_zeroCount() {
        metrics.recordKeysMigrated(0);
        assertThat(metrics.getKeysMigratedCount()).isZero();
    }
}

