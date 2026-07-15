package com.epam.edgefabric.cache_node_service.swim.controller;

import com.epam.edgefabric.cache_node_service.swim.config.SwimConfig;
import com.epam.edgefabric.cache_node_service.swim.detection.SuspicionTimer;
import com.epam.edgefabric.cache_node_service.swim.gossip.PiggybackQueue;
import com.epam.edgefabric.cache_node_service.swim.membership.MembershipList;
import com.epam.edgefabric.cache_node_service.swim.model.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/swim")
@Tag(name = "SWIM", description = "SWIM membership and health endpoints")
public class SwimController {

    private static final Logger log = LoggerFactory.getLogger(SwimController.class);

    private final SwimConfig config;
    private final MembershipList membershipList;
    private final PiggybackQueue piggybackQueue;
    private final SuspicionTimer suspicionTimer;

    public SwimController(SwimConfig config,
                          MembershipList membershipList,
                          PiggybackQueue piggybackQueue,
                          SuspicionTimer suspicionTimer) {
        this.config = config;
        this.membershipList = membershipList;
        this.piggybackQueue = piggybackQueue;
        this.suspicionTimer = suspicionTimer;
    }

    @PostMapping("/join")
    @Operation(summary = "Join SWIM cluster", description = "Registers a node in the SWIM membership list and returns active members.")
    @ApiResponse(responseCode = "200", description = "Join accepted or rejected", content = @Content(schema = @Schema(implementation = JoinResponse.class)))
    @ApiResponse(responseCode = "400", description = "Invalid join request", content = @Content(schema = @Schema(implementation = JoinResponse.class)))
    public ResponseEntity<JoinResponse> join(@RequestBody JoinRequest request) {
        log.info("JOIN request received from: {}", request);

        if (request.getNodeId() == null || request.getNodeId().isBlank()) {
            return ResponseEntity.badRequest()
                    .body(JoinResponse.rejected("nodeId is required"));
        }

        if (request.getAddress() == null || request.getAddress().isBlank()) {
            return ResponseEntity.badRequest()
                    .body(JoinResponse.rejected("address is required"));
        }

        if (request.getSwimPort() <= 0 || request.getSwimPort() > 65535) {
            return ResponseEntity.badRequest()
                    .body(JoinResponse.rejected("valid swimPort is required"));
        }

        if (request.getHttpPort() <= 0 || request.getHttpPort() > 65535) {
            return ResponseEntity.badRequest()
                    .body(JoinResponse.rejected("valid httpPort is required"));
        }

        Member existing = membershipList.getMember(request.getNodeId());
        if (existing != null && existing.getState().isRemoved()) {
            long deadSince = System.currentTimeMillis()
                    - existing.getLastStateChange();
            if (deadSince < config.getDeadNodeReclaimTime()) {
                log.warn("Rejecting JOIN from {} - declared dead {}ms ago (reclaim time: {}ms)",
                        request.getNodeId(), deadSince,
                        config.getDeadNodeReclaimTime());
                return ResponseEntity.ok(
                        JoinResponse.rejected(
                                "Node recently declared dead. " +
                                        "Wait " + (config.getDeadNodeReclaimTime() - deadSince)
                                        + "ms before rejoining."));
            }
        }

        MemberUpdate newMember = new MemberUpdate(
                request.getNodeId(),
                request.getAddress(),
                request.getSwimPort(),
                request.getHttpPort(),
                MemberState.ALIVE,
                0
        );

        membershipList.addMemberFromJoin(newMember);

        // The node is alive — it just sent us a JOIN request.
        // Cancel any suspicion timer that may still be running from a
        // previous session or a probe that fired during startup.
        suspicionTimer.cancelTimer(request.getNodeId());

        piggybackQueue.enqueue(newMember);

        List<MemberUpdate> activeMembers =
                membershipList.getActiveMemberUpdates();

        log.info("JOIN accepted for {}. Returned {} members.",
                request.getNodeId(), activeMembers.size());

        return ResponseEntity.ok(JoinResponse.success(activeMembers));
    }

    @GetMapping("/members")
    @Operation(summary = "Get all members", description = "Returns all known SWIM members including non-active states.")
    public List<MemberUpdate> getMembers() {
        return membershipList.getAllMembers().stream()
                .map(Member::toUpdate)
                .toList();
    }

    @GetMapping("/members/active")
    @Operation(summary = "Get active members", description = "Returns active SWIM members only.")
    public List<MemberUpdate> getActiveMembers() {
        return membershipList.getActiveMemberUpdates();
    }

    @GetMapping("/health")
    @Operation(summary = "Get SWIM health", description = "Returns runtime SWIM diagnostics including timers and membership counters.")
    public Map<String, Object> health() {
        Map<String, Object> info = new LinkedHashMap<>();

        Member self = membershipList.getSelf();
        info.put("nodeId", config.getNodeId());
        info.put("swimPort", config.getSwimPort());
        info.put("httpPort", config.getHttpPort());
        info.put("incarnation", self != null ? self.getIncarnation() : -1);

        info.put("totalMembers", membershipList.getTotalSize());
        info.put("activeMembers", membershipList.getActiveSize());
        info.put("activeSuspicionTimers", suspicionTimer.activeTimerCount());
        info.put("piggybackQueueSize", piggybackQueue.size());

        info.put("probeInterval", config.getProbeInterval());
        info.put("probeTimeout", config.getProbeTimeout());
        info.put("suspicionTimeout",
                config.calculateSuspicionTimeout(
                        membershipList.getActiveSize()));

        Map<String, Long> stateCounts = membershipList.getAllMembers()
                .stream()
                .collect(Collectors.groupingBy(
                        m -> m.getState().name(),
                        Collectors.counting()));
        info.put("membersByState", stateCounts);

        return info;
    }
}
