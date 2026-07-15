package com.epam.edgefabric.loadbalancer.rebalance.tracking;

import com.epam.edgefabric.loadbalancer.rebalance.model.ClusterState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ClusterStateService")
class ClusterStateServiceTest {

    private ClusterStateService service;

    @BeforeEach
    void setUp() {
        service = new ClusterStateService();
    }

    // ─── State transitions ────────────────────────────────────────────────────

    @Test
    @DisplayName("initial state is NORMAL")
    void initialState_isNormal() {
        assertThat(service.getState()).isEqualTo(ClusterState.NORMAL);
        assertThat(service.isRebalancing()).isFalse();
    }

    @Test
    @DisplayName("setState changes state from NORMAL to REBALANCING")
    void setState_normalToRebalancing() {
        service.setState(ClusterState.REBALANCING);
        assertThat(service.getState()).isEqualTo(ClusterState.REBALANCING);
        assertThat(service.isRebalancing()).isTrue();
    }

    @Test
    @DisplayName("setState changes state to DEGRADED")
    void setState_degraded() {
        service.setState(ClusterState.DEGRADED);
        assertThat(service.getState()).isEqualTo(ClusterState.DEGRADED);
        assertThat(service.isRebalancing()).isFalse();
    }

    @Test
    @DisplayName("setState to same state does not throw")
    void setState_sameState_noEffect() {
        service.setState(ClusterState.NORMAL);
        service.setState(ClusterState.NORMAL);
        assertThat(service.getState()).isEqualTo(ClusterState.NORMAL);
    }

    // ─── Pause / Resume ───────────────────────────────────────────────────────

    @Test
    @DisplayName("pause sets paused flag to true")
    void pause_setsPausedFlag() {
        service.pause();
        assertThat(service.isPaused()).isTrue();
    }

    @Test
    @DisplayName("resume clears paused flag")
    void resume_clearsPausedFlag() {
        service.pause();
        service.resume();
        assertThat(service.isPaused()).isFalse();
    }

    @Test
    @DisplayName("awaitResumeIfPaused returns immediately when not paused")
    void awaitResumeIfPaused_notPaused_returnsImmediately() throws InterruptedException {
        boolean result = service.awaitResumeIfPaused(5000L);
        assertThat(result).isTrue();
    }

    @Test
    @DisplayName("awaitResumeIfPaused times out and returns false")
    void awaitResumeIfPaused_timesOut_returnsFalse() throws InterruptedException {
        service.pause();
        boolean result = service.awaitResumeIfPaused(50L);
        assertThat(result).isFalse();
    }

    @Test
    @DisplayName("awaitResumeIfPaused returns true after resume is called from another thread")
    void awaitResumeIfPaused_resumedByAnotherThread_returnsTrue() throws Exception {
        service.pause();

        try (ExecutorService exec = Executors.newSingleThreadExecutor()) {
            Future<Boolean> future = exec.submit(() -> service.awaitResumeIfPaused(2000L));
            exec.shutdown();

            service.resume();

            assertThat(future.get(3, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    @DisplayName("awaitResumeIfPaused (no timeout) returns immediately when not paused")
    void awaitResumeIfPaused_noTimeout_notPaused() throws InterruptedException {
        // Should return immediately without blocking
        service.awaitResumeIfPaused();
        assertThat(service.isPaused()).isFalse();
    }

    // ─── Timeout adjustment ───────────────────────────────────────────────────

    @Test
    @DisplayName("getAdjustedTimeoutMs returns base timeout when NORMAL")
    void getAdjustedTimeoutMs_normal_returnBase() {
        service.setState(ClusterState.NORMAL);
        assertThat(service.getAdjustedTimeoutMs(1000L)).isEqualTo(1000L);
    }

    @Test
    @DisplayName("getAdjustedTimeoutMs returns 1.5x base when REBALANCING")
    void getAdjustedTimeoutMs_rebalancing_returns150Percent() {
        service.setState(ClusterState.REBALANCING);
        assertThat(service.getAdjustedTimeoutMs(1000L)).isEqualTo(1500L);
    }

    @Test
    @DisplayName("getAdjustedTimeoutMs returns 2x base when DEGRADED")
    void getAdjustedTimeoutMs_degraded_returns200Percent() {
        service.setState(ClusterState.DEGRADED);
        assertThat(service.getAdjustedTimeoutMs(1000L)).isEqualTo(2000L);
    }
}

