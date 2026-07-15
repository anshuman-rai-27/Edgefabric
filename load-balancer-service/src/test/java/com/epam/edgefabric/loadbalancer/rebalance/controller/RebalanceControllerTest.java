package com.epam.edgefabric.loadbalancer.rebalance.controller;

import com.epam.edgefabric.loadbalancer.rebalance.coordinator.RebalanceCoordinator;
import com.epam.edgefabric.loadbalancer.rebalance.model.ClusterState;
import com.epam.edgefabric.loadbalancer.rebalance.model.RebalanceStatus;
import com.epam.edgefabric.loadbalancer.rebalance.throttle.MigrationThrottler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("RebalanceController")
class RebalanceControllerTest {

    @Mock RebalanceCoordinator coordinator;
    @Mock MigrationThrottler throttler;

    private RebalanceController controller;

    private static final RebalanceStatus IDLE_STATUS = new RebalanceStatus(
            ClusterState.NORMAL, 0, 0, 0, 0, 0, 0.0, 0L, 0L, 0L, null, 1L);

    @BeforeEach
    void setUp() {
        controller = new RebalanceController(coordinator, throttler);
    }

    // ─── POST /start ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("start returns 200 and triggers rebalance when not in progress")
    void start_notInProgress_triggers() {
        when(coordinator.isRebalanceInProgress()).thenReturn(false);

        ResponseEntity<Map<String, String>> response = controller.start();
        Map<String, String> body = response.getBody();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(body).isNotNull().containsEntry("message", "Rebalance triggered");
        verify(coordinator).triggerRebalance();
    }

    @Test
    @DisplayName("start returns 400 when rebalance already in progress")
    void start_alreadyInProgress_returns400() {
        when(coordinator.isRebalanceInProgress()).thenReturn(true);

        ResponseEntity<Map<String, String>> response = controller.start();
        Map<String, String> body = response.getBody();

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(body).isNotNull().containsEntry("message", "Rebalance already in progress");
        verify(coordinator, never()).triggerRebalance();
    }

    // ─── POST /pause ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("pause delegates to coordinator and returns 200")
    void pause_delegates() {
        ResponseEntity<Map<String, String>> response = controller.pause();
        Map<String, String> body = response.getBody();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(body).isNotNull().containsEntry("message", "Rebalance paused");
        verify(coordinator).pauseRebalance();
    }

    // ─── POST /resume ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("resume delegates to coordinator and returns 200")
    void resume_delegates() {
        ResponseEntity<Map<String, String>> response = controller.resume();
        Map<String, String> body = response.getBody();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(body).isNotNull().containsEntry("message", "Rebalance resumed");
        verify(coordinator).resumeRebalance();
    }

    // ─── POST /cancel ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("cancel delegates to coordinator and returns 200")
    void cancel_delegates() {
        ResponseEntity<Map<String, String>> response = controller.cancel();
        Map<String, String> body = response.getBody();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(body).isNotNull().containsEntry("message", "Rebalance cancellation requested");
        verify(coordinator).cancelRebalance();
    }

    // ─── GET /status ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("status returns coordinator status with 200")
    void status_returnsCoordinatorStatus() {
        RebalanceStatus status = new RebalanceStatus(
                ClusterState.REBALANCING, 10, 5, 0, 4, 1, 0.5, 200L, 0L, 30L, Instant.now(), 10L);
        when(coordinator.getStatus()).thenReturn(status);

        ResponseEntity<RebalanceStatus> response = controller.status();
        RebalanceStatus body = response.getBody();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(body).isNotNull();
        assertThat(body.clusterState()).isEqualTo(ClusterState.REBALANCING);
        assertThat(body.totalTasks()).isEqualTo(10);
        assertThat(body.completedTasks()).isEqualTo(5);
    }

    @Test
    @DisplayName("status returns NORMAL status when idle")
    void status_idleState_returnsNormal() {
        when(coordinator.getStatus()).thenReturn(IDLE_STATUS);

        ResponseEntity<RebalanceStatus> response = controller.status();
        RebalanceStatus body = response.getBody();

        assertThat(body).isNotNull();
        assertThat(body.clusterState()).isEqualTo(ClusterState.NORMAL);
        assertThat(body.totalTasks()).isZero();
    }

    // ─── PUT /throttle ────────────────────────────────────────────────────────

    @Test
    @DisplayName("updateThrottle sets delay and returns current delay")
    void updateThrottle_setsDelayAndReturns() {
        when(throttler.getCurrentDelayMs()).thenReturn(200L);

        ResponseEntity<Map<String, Object>> response = controller.updateThrottle(200L);
        Map<String, Object> body = response.getBody();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(body).isNotNull()
                .containsEntry("message", "Throttle delay updated")
                .containsEntry("currentDelayMs", 200L);
        verify(throttler).setDelayMs(200L);
    }

    @Test
    @DisplayName("updateThrottle with zero delay delegates correctly")
    void updateThrottle_zeroDelay() {
        when(throttler.getCurrentDelayMs()).thenReturn(1L);

        controller.updateThrottle(0L);

        verify(throttler).setDelayMs(0L);
    }
}
