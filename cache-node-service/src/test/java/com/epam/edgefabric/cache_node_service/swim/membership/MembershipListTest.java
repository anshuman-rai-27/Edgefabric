package com.epam.edgefabric.cache_node_service.swim.membership;

import com.epam.edgefabric.cache_node_service.swim.config.SwimConfig;
import com.epam.edgefabric.cache_node_service.swim.model.Member;
import com.epam.edgefabric.cache_node_service.swim.model.MemberState;
import com.epam.edgefabric.cache_node_service.swim.model.MemberUpdate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MembershipListTest {

    private MembershipList membershipList;
    private SwimConfig config;

    @BeforeEach void setUp() {
        config = mock(SwimConfig.class);
        when(config.getNodeId()).thenReturn("self-node");
        when(config.getBindAddress()).thenReturn("127.0.0.1");
        when(config.getAdvertiseAddress()).thenReturn("127.0.0.1");
        when(config.getSwimPort()).thenReturn(7946);
        when(config.getHttpPort()).thenReturn(8080);

        membershipList = new MembershipList(config);
        membershipList.init();
    }

    @Test void initAndBasicAccessorsWork() {
        assertNotNull(membershipList.getSelf());
        assertEquals("self-node", membershipList.getSelf().getNodeId());
        assertEquals(1, membershipList.getTotalSize());
        assertEquals(1, membershipList.getActiveSize());
        assertTrue(membershipList.isSelf("self-node"));
        assertNull(membershipList.getMember("missing"));
        assertEquals(1, membershipList.getAllMembers().size());
        assertEquals(1, membershipList.getActiveMembers().size());
        assertEquals(1, membershipList.getActiveMemberUpdates().size());
        assertTrue(membershipList.getRandomMembers(3, null).isEmpty());
        assertNull(membershipList.getNextProbeTarget());
    }

    @Test void applyUpdateHandlesNullAndSelfUpdates() {
        MembershipList.ApplyResult nullResult = membershipList.applyUpdate(null);
        assertEquals(MembershipList.ApplyResult.Action.NO_CHANGE, nullResult.getAction());
        assertFalse(nullResult.isChanged());

        MemberUpdate nullNodeIdUpdate = mock(MemberUpdate.class);
        when(nullNodeIdUpdate.getNodeId()).thenReturn(null);
        assertEquals(MembershipList.ApplyResult.Action.NO_CHANGE, membershipList.applyUpdate(nullNodeIdUpdate).getAction());

        MembershipList.ApplyResult suspectResult = membershipList.applyUpdate(update("self-node", MemberState.SUSPECT,5));
        assertEquals(MembershipList.ApplyResult.Action.SELF_REFUTED, suspectResult.getAction());
        assertTrue(suspectResult.isChanged());
        assertEquals(MemberState.SUSPECT, suspectResult.getPreviousState());
        assertEquals(MemberState.ALIVE, suspectResult.getCurrentState());
        assertNotNull(suspectResult.getBroadcastUpdate());
        assertEquals(MemberState.ALIVE, membershipList.getSelf().getState());
        assertEquals(6, membershipList.getSelf().getIncarnation());

        MembershipList.ApplyResult deadResult = membershipList.applyUpdate(update("self-node", MemberState.DEAD,6));
        assertEquals(MembershipList.ApplyResult.Action.SELF_REFUTED, deadResult.getAction());
        assertEquals(MemberState.SUSPECT, deadResult.getPreviousState());
        assertEquals(MemberState.ALIVE, deadResult.getCurrentState());
        assertNotNull(deadResult.getBroadcastUpdate());
        assertEquals(MemberState.ALIVE, membershipList.getSelf().getState());
        assertEquals(7, membershipList.getSelf().getIncarnation()); // max(6,6)+1

        assertEquals(
                MembershipList.ApplyResult.Action.NO_CHANGE,
                membershipList.applyUpdate(update("self-node", MemberState.ALIVE,6)).getAction()
        );
    }

    @Test void applyUpdateHandlesRemoteOverrideRules() {
        MembershipList.ApplyResult removedNewNode = membershipList.applyUpdate(update("removed-node", MemberState.DEAD,1));
        assertEquals(MembershipList.ApplyResult.Action.NO_CHANGE, removedNewNode.getAction());
        assertNull(membershipList.getMember("removed-node"));

        MembershipList.ApplyResult newMember = membershipList.applyUpdate(update("node-1", MemberState.ALIVE,1));
        assertEquals(MembershipList.ApplyResult.Action.STATE_CHANGED, newMember.getAction());
        assertTrue(newMember.isChanged());
        assertNull(newMember.getPreviousState());
        assertEquals(MemberState.ALIVE, newMember.getCurrentState());

        MembershipList.ApplyResult higherInc = membershipList.applyUpdate(
                new Member("node-1", "10.0.0.1",9001,9101, MemberState.SUSPECT,2).toUpdate()
        );
        assertEquals(MembershipList.ApplyResult.Action.STATE_CHANGED, higherInc.getAction());
        assertEquals(MemberState.ALIVE, higherInc.getPreviousState());
        assertEquals(MemberState.SUSPECT, higherInc.getCurrentState());
        assertEquals(MemberState.SUSPECT, membershipList.getMember("node-1").getState());
        assertEquals(2, membershipList.getMember("node-1").getIncarnation());
        assertEquals("10.0.0.1", membershipList.getMember("node-1").getAddress());

        MembershipList.ApplyResult sameIncLowerPriority = membershipList.applyUpdate(
                new Member("node-1", "10.0.0.2",9002,9102, MemberState.ALIVE,2).toUpdate()
        );
        assertEquals(MembershipList.ApplyResult.Action.NO_CHANGE, sameIncLowerPriority.getAction());
        assertEquals(MemberState.SUSPECT, membershipList.getMember("node-1").getState());
        assertEquals("10.0.0.1", membershipList.getMember("node-1").getAddress());

        MembershipList.ApplyResult sameIncHigherPriority = membershipList.applyUpdate(
                new Member("node-1", "10.0.0.2",9002,9102, MemberState.DEAD,2).toUpdate()
        );
        assertEquals(MembershipList.ApplyResult.Action.STATE_CHANGED, sameIncHigherPriority.getAction());
        assertEquals(MemberState.SUSPECT, sameIncHigherPriority.getPreviousState());
        assertEquals(MemberState.DEAD, sameIncHigherPriority.getCurrentState());

        MembershipList.ApplyResult sameStateLowerInc = membershipList.applyUpdate(
                new Member("node-1", "10.0.0.3",9003,9103, MemberState.DEAD,1).toUpdate()
        );
        assertEquals(MembershipList.ApplyResult.Action.NO_CHANGE, sameStateLowerInc.getAction());

        membershipList.applyUpdate(update("node-1", MemberState.DEAD,3));
        MembershipList.ApplyResult removedExistingIgnored = membershipList.applyUpdate(update("node-1", MemberState.ALIVE,4));
        assertEquals(MembershipList.ApplyResult.Action.NO_CHANGE, removedExistingIgnored.getAction());

        membershipList.applyUpdate(new Member("node-2", "10.0.0.4",9004,9104, MemberState.SUSPECT,5).toUpdate());
        MembershipList.ApplyResult lowerIncDifferentState = membershipList.applyUpdate(update("node-2", MemberState.ALIVE,4));
        assertEquals(MembershipList.ApplyResult.Action.NO_CHANGE, lowerIncDifferentState.getAction());
    }

    @Test void markOperationsAndCleanupWork() {
        membershipList.applyUpdate(update("node-1", MemberState.ALIVE,1));

        MemberUpdate suspect = membershipList.markSuspect("node-1");
        assertNotNull(suspect);
        assertEquals(MemberState.SUSPECT, suspect.getState());
        assertNull(membershipList.markSuspect("node-1"));

        MemberUpdate dead = membershipList.markDead("node-1");
        assertNotNull(dead);
        assertEquals(MemberState.DEAD, dead.getState());
        assertNull(membershipList.markDead("node-1"));

        MemberUpdate selfLeft = membershipList.markSelfLeft();
        assertNotNull(selfLeft);
        assertEquals(MemberState.LEFT, selfLeft.getState());
        assertEquals(MemberState.LEFT, membershipList.getSelf().getState());

        ReflectionTestUtils.setField(members().get("node-1"), "lastStateChange", System.currentTimeMillis() -10_000);
        membershipList.removeExpiredDeadNodes(1_000);

        assertNull(membershipList.getMember("node-1"));
        assertNotNull(membershipList.getMember("self-node"));
    }

    @Test void getNextProbeTargetHandlesActiveAndStaleProbeOrder() {
        membershipList.applyUpdate(update("node-1", MemberState.ALIVE,1));

        Member firstTarget = membershipList.getNextProbeTarget();
        assertNotNull(firstTarget);
        assertEquals("node-1", firstTarget.getNodeId());

        probeOrder().clear();
        probeOrder().add("node-1");
        ReflectionTestUtils.setField(membershipList, "probeIndex",0);
        membershipList.markDead("node-1");

        assertNull(membershipList.getNextProbeTarget());
    }

    @Test void addMemberFromJoinAndRandomSelectionWork() {
        membershipList.addMemberFromJoin(update("self-node", MemberState.ALIVE,10));
        assertEquals(1, membershipList.getTotalSize());

        membershipList.addMemberFromJoin(new Member("node-1", "10.0.0.1",7001,8001, MemberState.ALIVE,1).toUpdate());
        membershipList.addMemberFromJoin(new Member("node-2", "10.0.0.2",7002,8002, MemberState.ALIVE,2).toUpdate());
        membershipList.addMemberFromJoin(new Member("node-3", "10.0.0.3",7003,8003, MemberState.LEFT,1).toUpdate());

        membershipList.addMemberFromJoin(new Member("node-1", "old-host",1,1, MemberState.SUSPECT,0).toUpdate());
        assertEquals("10.0.0.1", membershipList.getMember("node-1").getAddress());

        membershipList.addMemberFromJoin(new Member("node-1", "10.0.0.10",7010,8010, MemberState.SUSPECT,1).toUpdate());
        assertEquals(MemberState.SUSPECT, membershipList.getMember("node-1").getState());
        assertEquals("10.0.0.10", membershipList.getMember("node-1").getAddress());

        List<Member> randomMembers = membershipList.getRandomMembers(5, "node-2");
        assertEquals(1, randomMembers.size());
        assertEquals("node-1", randomMembers.get(0).getNodeId());
    }

    private MemberUpdate update(String nodeId, MemberState state, int incarnation) {
        return new Member(
                nodeId,
                "127.0.0." + Math.max(1, incarnation),
                7000 + incarnation,
                8000 + incarnation,
                state,
                incarnation ).toUpdate();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Member> members() {
        return (Map<String, Member>) Objects.requireNonNull(ReflectionTestUtils.getField(membershipList, "members"));
    }

    @SuppressWarnings("unchecked")
    private List<String> probeOrder() {
        return (List<String>) Objects.requireNonNull(
                ReflectionTestUtils.getField(membershipList, "probeOrder")
        );
    }
}
