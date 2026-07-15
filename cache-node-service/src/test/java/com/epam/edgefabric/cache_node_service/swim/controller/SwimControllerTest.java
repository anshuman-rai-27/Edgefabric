package com.epam.edgefabric.cache_node_service.swim.controller;

import com.epam.edgefabric.cache_node_service.swim.config.SwimConfig;
import com.epam.edgefabric.cache_node_service.swim.detection.SuspicionTimer;
import com.epam.edgefabric.cache_node_service.swim.gossip.PiggybackQueue;
import com.epam.edgefabric.cache_node_service.swim.membership.MembershipList;
import com.epam.edgefabric.cache_node_service.swim.model.JoinRequest;
import com.epam.edgefabric.cache_node_service.swim.model.JoinResponse;
import com.epam.edgefabric.cache_node_service.swim.model.Member;
import com.epam.edgefabric.cache_node_service.swim.model.MemberState;
import com.epam.edgefabric.cache_node_service.swim.model.MemberUpdate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SwimControllerTest {

    @Mock
    private SwimConfig config;
    @Mock
    private MembershipList membershipList;
    @Mock
    private PiggybackQueue piggybackQueue;
    @Mock
    private SuspicionTimer suspicionTimer;

    private SwimController controller;

    @BeforeEach
    void setUp() {
        controller = new SwimController(config, membershipList, piggybackQueue, suspicionTimer);
    }

    @Test
    void joinReturnsBadRequestForNullAndBlankNodeId() {
        JoinRequest nullRequest = new JoinRequest(null, "10.0.0.1", 7946, 8080);
        JoinRequest blankRequest = new JoinRequest("   ", "10.0.0.1", 7946, 8080);

        ResponseEntity<JoinResponse> nullResponse = controller.join(nullRequest);
        ResponseEntity<JoinResponse> blankResponse = controller.join(blankRequest);

        assertEquals(HttpStatus.BAD_REQUEST, nullResponse.getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, blankResponse.getStatusCode());

        assertNotNull(nullResponse.getBody());
        assertFalse(nullResponse.getBody().isAccepted());
        assertEquals("nodeId is required", nullResponse.getBody().getMessage());

        assertNotNull(blankResponse.getBody());
        assertFalse(blankResponse.getBody().isAccepted());
        assertEquals("nodeId is required", blankResponse.getBody().getMessage());

        verify(membershipList, never()).getMember(any());
        verify(membershipList, never()).addMemberFromJoin(any());
        verify(piggybackQueue, never()).enqueue(any());
    }

    @Test
    void joinRejectsRecentlyRemovedNode() {
        JoinRequest request = new JoinRequest("node-1", "10.0.0.1", 7946, 8080);
        Member deadMember = new Member("node-1", "10.0.0.1", 7946, 8080, MemberState.DEAD, 1);
        deadMember.setLastStateChange(System.currentTimeMillis() - 1_000);

        when(membershipList.getMember("node-1")).thenReturn(deadMember);
        when(config.getDeadNodeReclaimTime()).thenReturn(10_000L);

        ResponseEntity<JoinResponse> response = controller.join(request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        assertFalse(response.getBody().isAccepted());
        assertTrue(response.getBody().getMessage().contains("Node recently declared dead. Wait "));
        assertTrue(response.getBody().getMessage().contains("ms before rejoining."));

        verify(membershipList, never()).addMemberFromJoin(any());
        verify(piggybackQueue, never()).enqueue(any());
        verify(membershipList, never()).getActiveMemberUpdates();
    }

    @Test
    void joinAcceptsWhenRemovedNodeReclaimTimeElapsed() {
        JoinRequest request = new JoinRequest("node-1", "10.0.0.1", 7001, 8001);
        Member deadMember = new Member("node-1", "old-host", 1, 2, MemberState.DEAD, 7);
        deadMember.setLastStateChange(System.currentTimeMillis() - 20_000);
        List<MemberUpdate> activeMembers = List.of(
                new Member("self", "127.0.0.1", 7946, 8080, MemberState.ALIVE, 3).toUpdate()
        );

        when(membershipList.getMember("node-1")).thenReturn(deadMember);
        when(config.getDeadNodeReclaimTime()).thenReturn(5_000L);
        when(membershipList.getActiveMemberUpdates()).thenReturn(activeMembers);

        ResponseEntity<JoinResponse> response = controller.join(request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        assertTrue(response.getBody().isAccepted());
        assertEquals("Welcome to the cluster", response.getBody().getMessage());
        assertEquals(1, response.getBody().getMembers().size());

        ArgumentCaptor<MemberUpdate> addCaptor = ArgumentCaptor.forClass(MemberUpdate.class);
        verify(membershipList).addMemberFromJoin(addCaptor.capture());

        MemberUpdate added = addCaptor.getValue();
        assertEquals("node-1", added.getNodeId());
        assertEquals("10.0.0.1", added.getAddress());
        assertEquals(7001, added.getSwimPort());
        assertEquals(8001, added.getHttpPort());
        assertEquals(MemberState.ALIVE, added.getState());
        assertEquals(0, added.getIncarnation());

        verify(piggybackQueue).enqueue(any(MemberUpdate.class));
        verify(membershipList).getActiveMemberUpdates();
    }

    @Test
    void joinAcceptsWhenExistingNodeIsNotRemoved() {
        JoinRequest request = new JoinRequest("node-1", "10.0.0.1", 7001, 8001);
        Member aliveMember = new Member("node-1", "10.0.0.1", 7001, 8001, MemberState.ALIVE, 2);

        when(membershipList.getMember("node-1")).thenReturn(aliveMember);
        when(membershipList.getActiveMemberUpdates()).thenReturn(List.of());

        ResponseEntity<JoinResponse> response = controller.join(request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        assertTrue(response.getBody().isAccepted());

        verify(membershipList).addMemberFromJoin(any(MemberUpdate.class));
        verify(piggybackQueue).enqueue(any(MemberUpdate.class));
    }

    @Test
    void joinAcceptsWhenNodeIsUnknown() {
        JoinRequest request = new JoinRequest("new-node", "10.0.0.9", 7009, 8009);

        when(membershipList.getMember("new-node")).thenReturn(null);
        when(membershipList.getActiveMemberUpdates()).thenReturn(List.of());

        ResponseEntity<JoinResponse> response = controller.join(request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        assertTrue(response.getBody().isAccepted());

        verify(membershipList).addMemberFromJoin(any(MemberUpdate.class));
        verify(piggybackQueue).enqueue(any(MemberUpdate.class));
    }

    @Test
    void getMembersMapsAllMembersToMemberUpdates() {
        List<Member> members = List.of(
                new Member("n1", "10.0.0.1", 7001, 8001, MemberState.ALIVE, 1),
                new Member("n2", "10.0.0.2", 7002, 8002, MemberState.LEFT, 2)
        );
        when(membershipList.getAllMembers()).thenReturn(members);

        List<MemberUpdate> updates = controller.getMembers();

        assertEquals(2, updates.size());
        assertEquals("n1", updates.get(0).getNodeId());
        assertEquals(MemberState.ALIVE, updates.get(0).getState());
        assertEquals("n2", updates.get(1).getNodeId());
        assertEquals(MemberState.LEFT, updates.get(1).getState());
    }

    @Test
    void getActiveMembersReturnsMembershipListUpdates() {
        List<MemberUpdate> active = List.of(
                new Member("n1", "10.0.0.1", 7001, 8001, MemberState.ALIVE, 1).toUpdate()
        );
        when(membershipList.getActiveMemberUpdates()).thenReturn(active);

        List<MemberUpdate> actual = controller.getActiveMembers();

        assertSame(active, actual);
    }

    @Test
    void healthBuildsDiagnosticMapWhenSelfExists() {
        Member self = new Member("self-node", "127.0.0.1", 7946, 8080, MemberState.ALIVE, 9);
        List<Member> allMembers = List.of(
                self,
                new Member("n1", "10.0.0.1", 7001, 8001, MemberState.SUSPECT, 1),
                new Member("n2", "10.0.0.2", 7002, 8002, MemberState.DEAD, 1)
        );

        when(membershipList.getSelf()).thenReturn(self);
        when(config.getNodeId()).thenReturn("self-node");
        when(config.getSwimPort()).thenReturn(7946);
        when(config.getHttpPort()).thenReturn(8080);
        when(membershipList.getTotalSize()).thenReturn(3);
        when(membershipList.getActiveSize()).thenReturn(2);
        when(suspicionTimer.activeTimerCount()).thenReturn(1);
        when(piggybackQueue.size()).thenReturn(4);
        when(config.getProbeInterval()).thenReturn(1000);
        when(config.getProbeTimeout()).thenReturn(500);
        when(config.calculateSuspicionTimeout(2)).thenReturn(4000L);
        when(membershipList.getAllMembers()).thenReturn(allMembers);

        Map<String, Object> health = controller.health();

        assertEquals("self-node", health.get("nodeId"));
        assertEquals(7946, health.get("swimPort"));
        assertEquals(8080, health.get("httpPort"));
        assertEquals(9, health.get("incarnation"));
        assertEquals(3, health.get("totalMembers"));
        assertEquals(2, health.get("activeMembers"));
        assertEquals(1, health.get("activeSuspicionTimers"));
        assertEquals(4, health.get("piggybackQueueSize"));
        assertEquals(1000, health.get("probeInterval"));
        assertEquals(500, health.get("probeTimeout"));
        assertEquals(4000L, health.get("suspicionTimeout"));

        @SuppressWarnings("unchecked")
        Map<String, Long> membersByState = (Map<String, Long>) health.get("membersByState");
        assertEquals(1L, membersByState.get("ALIVE"));
        assertEquals(1L, membersByState.get("SUSPECT"));
        assertEquals(1L, membersByState.get("DEAD"));

        verify(config).calculateSuspicionTimeout(2);
    }

    @Test
    void healthUsesMinusOneIncarnationWhenSelfMissing() {
        when(membershipList.getSelf()).thenReturn(null);
        when(config.getNodeId()).thenReturn("self-node");
        when(config.getSwimPort()).thenReturn(7946);
        when(config.getHttpPort()).thenReturn(8080);
        when(membershipList.getTotalSize()).thenReturn(1);
        when(membershipList.getActiveSize()).thenReturn(1);
        when(suspicionTimer.activeTimerCount()).thenReturn(0);
        when(piggybackQueue.size()).thenReturn(0);
        when(config.getProbeInterval()).thenReturn(1000);
        when(config.getProbeTimeout()).thenReturn(500);
        when(config.calculateSuspicionTimeout(1)).thenReturn(1000L);
        when(membershipList.getAllMembers()).thenReturn(List.of());

        Map<String, Object> health = controller.health();

        assertEquals(-1, health.get("incarnation"));
        @SuppressWarnings("unchecked")
        Map<String, Long> membersByState = (Map<String, Long>) health.get("membersByState");
        assertTrue(membersByState.isEmpty());
    }

    @Test
    void joinReturnsBadRequestForNullAndBlankAddress() {
        JoinRequest nullAddress = new JoinRequest("node-1", null, 7946, 8080);
        JoinRequest blankAddress = new JoinRequest("node-1", "   ", 7946, 8080);

        ResponseEntity<JoinResponse> nullResponse = controller.join(nullAddress);
        ResponseEntity<JoinResponse> blankResponse = controller.join(blankAddress);

        assertEquals(HttpStatus.BAD_REQUEST, nullResponse.getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, blankResponse.getStatusCode());

        assertNotNull(nullResponse.getBody());
        assertFalse(nullResponse.getBody().isAccepted());
        assertEquals("address is required", nullResponse.getBody().getMessage());

        assertNotNull(blankResponse.getBody());
        assertFalse(blankResponse.getBody().isAccepted());
        assertEquals("address is required", blankResponse.getBody().getMessage());

        verify(membershipList, never()).getMember(any());
        verify(membershipList, never()).addMemberFromJoin(any());
        verify(piggybackQueue, never()).enqueue(any());
    }

    @Test
    void joinReturnsBadRequestForInvalidSwimPort() {
        JoinRequest zeroSwimPort = new JoinRequest("node-1", "10.0.0.1", 0, 8080);
        JoinRequest highSwimPort = new JoinRequest("node-1", "10.0.0.1", 65536, 8080);

        ResponseEntity<JoinResponse> zeroResponse = controller.join(zeroSwimPort);
        ResponseEntity<JoinResponse> highResponse = controller.join(highSwimPort);

        assertEquals(HttpStatus.BAD_REQUEST, zeroResponse.getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, highResponse.getStatusCode());

        assertNotNull(zeroResponse.getBody());
        assertFalse(zeroResponse.getBody().isAccepted());
        assertEquals("valid swimPort is required", zeroResponse.getBody().getMessage());

        assertNotNull(highResponse.getBody());
        assertFalse(highResponse.getBody().isAccepted());
        assertEquals("valid swimPort is required", highResponse.getBody().getMessage());

        verify(membershipList, never()).getMember(any());
        verify(membershipList, never()).addMemberFromJoin(any());
        verify(piggybackQueue, never()).enqueue(any());
    }

    @Test
    void joinReturnsBadRequestForInvalidHttpPort() {
        JoinRequest zeroHttpPort = new JoinRequest("node-1", "10.0.0.1", 7946, 0);
        JoinRequest highHttpPort = new JoinRequest("node-1", "10.0.0.1", 7946, 65536);

        ResponseEntity<JoinResponse> zeroResponse = controller.join(zeroHttpPort);
        ResponseEntity<JoinResponse> highResponse = controller.join(highHttpPort);

        assertEquals(HttpStatus.BAD_REQUEST, zeroResponse.getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, highResponse.getStatusCode());

        assertNotNull(zeroResponse.getBody());
        assertFalse(zeroResponse.getBody().isAccepted());
        assertEquals("valid httpPort is required", zeroResponse.getBody().getMessage());

        assertNotNull(highResponse.getBody());
        assertFalse(highResponse.getBody().isAccepted());
        assertEquals("valid httpPort is required", highResponse.getBody().getMessage());

        verify(membershipList, never()).getMember(any());
        verify(membershipList, never()).addMemberFromJoin(any());
        verify(piggybackQueue, never()).enqueue(any());
    }
}
