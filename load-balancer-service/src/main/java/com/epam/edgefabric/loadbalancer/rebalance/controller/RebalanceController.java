package com.epam.edgefabric.loadbalancer.rebalance.controller;

import com.epam.edgefabric.loadbalancer.rebalance.coordinator.RebalanceCoordinator;
import com.epam.edgefabric.loadbalancer.rebalance.model.RebalanceStatus;
import com.epam.edgefabric.loadbalancer.rebalance.throttle.MigrationThrottler;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/internal/rebalance")
@RequiredArgsConstructor
public class RebalanceController {

    private static final String MESSAGE_KEY = "message";

    private final RebalanceCoordinator coordinator;
    private final MigrationThrottler throttler;

    @PostMapping("/start")
    public ResponseEntity<Map<String, String>> start() {
        if (coordinator.isRebalanceInProgress()) {
            return ResponseEntity.badRequest()
                    .body(Map.of(MESSAGE_KEY, "Rebalance already in progress"));
        }
        coordinator.triggerRebalance();
        return ResponseEntity.ok(Map.of(MESSAGE_KEY, "Rebalance triggered"));
    }

    @PostMapping("/pause")
    public ResponseEntity<Map<String, String>> pause() {
        coordinator.pauseRebalance();
        return ResponseEntity.ok(Map.of(MESSAGE_KEY, "Rebalance paused"));
    }

    @PostMapping("/resume")
    public ResponseEntity<Map<String, String>> resume() {
        coordinator.resumeRebalance();
        return ResponseEntity.ok(Map.of(MESSAGE_KEY, "Rebalance resumed"));
    }

    @PostMapping("/cancel")
    public ResponseEntity<Map<String, String>> cancel() {
        coordinator.cancelRebalance();
        return ResponseEntity.ok(Map.of(MESSAGE_KEY, "Rebalance cancellation requested"));
    }

    @GetMapping("/status")
    public ResponseEntity<RebalanceStatus> status() {
        return ResponseEntity.ok(coordinator.getStatus());
    }

    @PutMapping("/throttle")
    public ResponseEntity<Map<String, Object>> updateThrottle(
            @RequestParam(value = "delayMs") long delayMs) {
        throttler.setDelayMs(delayMs);
        return ResponseEntity.ok(Map.of(
                MESSAGE_KEY, "Throttle delay updated",
                "currentDelayMs", throttler.getCurrentDelayMs()));
    }
}

