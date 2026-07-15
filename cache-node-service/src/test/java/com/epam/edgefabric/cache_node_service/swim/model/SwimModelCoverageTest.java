package com.epam.edgefabric.cache_node_service.swim.model;

import com.epam.edgefabric.cache_node_service.swim.event.MembershipEvent;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SwimModelCoverageTest {

    // Verifies member value behavior including clone/update conversion and identity semantics.
    @Test
    void member_shouldSupportCoreHelpersAndIdentityMethods() {
        Member member = new Member("node-1", "127.0.0.1", 7946, 8080, MemberState.ALIVE, 1);

        assertEquals("127.0.0.1:7946", member.swimAddress());
        assertEquals("http://127.0.0.1:8080", member.httpBaseUrl());

        Member copy = member.copy();
        assertEquals(member, copy);
        assertEquals(member.hashCode(), copy.hashCode());

        MemberUpdate update = member.toUpdate();
        assertEquals("node-1", update.getNodeId());

        long beforeStateChange = member.getLastStateChange();
        member.setState(MemberState.SUSPECT);
        assertTrue(member.getLastStateChange() >= beforeStateChange);

        assertNotNull(member);
        assertNotEquals(new Object(), member);
        assertTrue(member.toString().contains("node-1"));
    }

    // Verifies SwimMessage factory helpers, mutators, and string rendering.
    @Test
    void swimMessage_shouldBuildPingAckAndPingReqForms() {
        Member target = new Member("node-2", "10.0.0.2", 7947, 8081, MemberState.ALIVE, 2);
        List<MemberUpdate> updates = List.of(new MemberUpdate("node-3", "10.0.0.3", 7948, 8082, MemberState.SUSPECT, 3));

        SwimMessage ping = SwimMessage.createPing(11L, "node-1", "10.0.0.1", 7946, updates);
        SwimMessage ack = SwimMessage.createAck(12L, "node-1", "10.0.0.1", 7946, null);
        SwimMessage pingReq = SwimMessage.createPingReq(13L, "node-4", "10.0.0.4", 7949, target, updates);

        assertEquals(SwimMessage.Type.PING, ping.getType());
        assertEquals(1, ping.getPiggyback().size());
        assertEquals(SwimMessage.Type.ACK, ack.getType());
        assertTrue(ack.getPiggyback().isEmpty());
        assertEquals(SwimMessage.Type.PING_REQ, pingReq.getType());
        assertEquals("node-2", pingReq.getTargetNodeId());
        assertEquals("10.0.0.4", pingReq.getRequesterAddress());

        SwimMessage mutable = new SwimMessage();
        mutable.setType(SwimMessage.Type.ACK);
        mutable.setSequenceNumber(99L);
        mutable.setSenderNodeId("sender");
        mutable.setSenderAddress("host");
        mutable.setSenderSwimPort(7000);
        mutable.setTargetNodeId("target");
        mutable.setTargetAddress("target-host");
        mutable.setTargetSwimPort(7001);
        mutable.setRequesterAddress("req");
        mutable.setRequesterSwimPort(7002);
        mutable.setPiggyback(new ArrayList<>(updates));

        assertEquals(99L, mutable.getSequenceNumber());
        assertEquals("sender", mutable.getSenderNodeId());
        assertTrue(mutable.toString().contains("seq=99"));
    }

    // Verifies JoinRequest, JoinResponse, MemberUpdate, and MemberState utility paths.
    @Test
    void joinAndUpdateModels_shouldSupportFactoriesAndMutators() {
        JoinRequest request = new JoinRequest("node-5", "10.0.0.5", 7950, 8085);
        request.setNodeId("node-6");
        request.setAddress("10.0.0.6");
        request.setSwimPort(7951);
        request.setHttpPort(8086);

        assertEquals("node-6", request.getNodeId());
        assertTrue(request.toString().contains("node-6"));

        MemberUpdate update = new MemberUpdate("node-7", "10.0.0.7", 7952, 8087, MemberState.ALIVE, 7);
        update.setState(MemberState.DEAD);
        update.setIncarnation(8);

        Member mapped = update.toMember();
        assertEquals("node-7", mapped.getNodeId());
        assertEquals(MemberState.DEAD, mapped.getState());
        assertTrue(update.toString().contains("node-7"));

        JoinResponse success = JoinResponse.success(List.of(update));
        JoinResponse rejected = JoinResponse.rejected("busy");

        assertTrue(success.isAccepted());
        assertFalse(rejected.isAccepted());
        assertEquals("busy", rejected.getMessage());
        assertEquals(0, rejected.getMembers().size());

        success.setAccepted(false);
        success.setMessage("changed");
        success.setMembers(new ArrayList<>());
        assertFalse(success.isAccepted());
        assertTrue(success.toString().contains("changed"));

        assertTrue(MemberState.SUSPECT.overrides(MemberState.ALIVE));
        assertFalse(MemberState.ALIVE.overrides(MemberState.SUSPECT));
        assertTrue(MemberState.SUSPECT.isActive());
        assertTrue(MemberState.LEFT.isRemoved());
    }

    // Verifies membership event factories and toString state transitions.
    @Test
    void membershipEvent_shouldExposeFactoryEventTypes() {
        Member member = new Member("node-8", "10.0.0.8", 7953, 8088, MemberState.ALIVE, 1);

        MembershipEvent joined = MembershipEvent.joined(this, member);
        MembershipEvent suspected = MembershipEvent.suspected(this, member);
        MembershipEvent recovered = MembershipEvent.recovered(this, member);

        member.setState(MemberState.DEAD);
        MembershipEvent dead = MembershipEvent.dead(this, member);
        MembershipEvent left = MembershipEvent.left(this, member);

        assertEquals(MembershipEvent.EventType.MEMBER_JOINED, joined.getEventType());
        assertEquals(MemberState.ALIVE, suspected.getPreviousState());
        assertEquals(MemberState.SUSPECT, recovered.getPreviousState());
        assertEquals(MembershipEvent.EventType.MEMBER_DEAD, dead.getEventType());
        assertEquals(MembershipEvent.EventType.MEMBER_LEFT, left.getEventType());
        assertTrue(dead.toString().contains("node-8"));
    }

    // Verifies Member equals with null, different type, and same reference.
    @Test
    void member_equalsShouldHandleEdgeCases() {
        Member m1 = new Member("node-1", "127.0.0.1", 7946, 8080, MemberState.ALIVE, 1);
        Member m2 = new Member("node-1", "10.0.0.1", 9999, 9999, MemberState.DEAD, 5);
        Member m3 = new Member("node-2", "127.0.0.1", 7946, 8080, MemberState.ALIVE, 1);

        assertEquals(m1, m1);
        assertEquals(m1, m2);
        assertNotEquals(m1, m3);
        assertNotEquals(null, m1);
        assertNotEquals("not-a-member", m1);
    }

    // Verifies Member default constructor and all setters.
    @Test
    void member_defaultConstructorAndSetters() {
        Member m = new Member();
        m.setNodeId("n1");
        m.setAddress("10.0.0.1");
        m.setSwimPort(7946);
        m.setHttpPort(8080);
        m.setState(MemberState.ALIVE);
        m.setIncarnation(3);
        m.setLastStateChange(12345L);

        assertEquals("n1", m.getNodeId());
        assertEquals("10.0.0.1", m.getAddress());
        assertEquals(7946, m.getSwimPort());
        assertEquals(8080, m.getHttpPort());
        assertEquals(MemberState.ALIVE, m.getState());
        assertEquals(3, m.getIncarnation());
        assertEquals(12345L, m.getLastStateChange());
    }

    // Verifies MemberUpdate default constructor and all setters.
    @Test
    void memberUpdate_defaultConstructorAndSetters() {
        MemberUpdate u = new MemberUpdate();
        u.setNodeId("n2");
        u.setAddress("10.0.0.2");
        u.setSwimPort(7947);
        u.setHttpPort(8081);
        u.setState(MemberState.SUSPECT);
        u.setIncarnation(5);

        assertEquals("n2", u.getNodeId());
        assertEquals("10.0.0.2", u.getAddress());
        assertEquals(7947, u.getSwimPort());
        assertEquals(8081, u.getHttpPort());
        assertEquals(MemberState.SUSPECT, u.getState());
        assertEquals(5, u.getIncarnation());
    }

    // Verifies JoinRequest default constructor.
    @Test
    void joinRequest_defaultConstructor() {
        JoinRequest jr = new JoinRequest();
        assertNull(jr.getNodeId());
        assertNull(jr.getAddress());
        assertEquals(0, jr.getSwimPort());
        assertEquals(0, jr.getHttpPort());
    }

    // Verifies JoinResponse default constructor and null members handling.
    @Test
    void joinResponse_defaultConstructorAndNullMembers() {
        JoinResponse jr = new JoinResponse();
        assertFalse(jr.isAccepted());
        assertNull(jr.getMessage());

        JoinResponse withNull = new JoinResponse(true, "ok", null);
        assertNotNull(withNull.getMembers());
        assertTrue(withNull.getMembers().isEmpty());
    }

    // Verifies MemberState priority ordering and all state categorizations.
    @Test
    void memberState_shouldCoverAllStatesAndPriorities() {
        assertEquals(1, MemberState.ALIVE.getPriority());
        assertEquals(2, MemberState.SUSPECT.getPriority());
        assertEquals(3, MemberState.DEAD.getPriority());
        assertEquals(4, MemberState.LEFT.getPriority());

        assertTrue(MemberState.DEAD.overrides(MemberState.SUSPECT));
        assertTrue(MemberState.LEFT.overrides(MemberState.DEAD));
        assertFalse(MemberState.ALIVE.overrides(MemberState.ALIVE));

        assertTrue(MemberState.ALIVE.isActive());
        assertTrue(MemberState.SUSPECT.isActive());
        assertFalse(MemberState.DEAD.isActive());
        assertFalse(MemberState.LEFT.isActive());

        assertFalse(MemberState.ALIVE.isRemoved());
        assertFalse(MemberState.SUSPECT.isRemoved());
        assertTrue(MemberState.DEAD.isRemoved());
        assertTrue(MemberState.LEFT.isRemoved());
    }

    // Verifies MembershipEvent constructor and toString for joined (null previous state).
    @Test
    void membershipEvent_joinedShouldHaveNullPreviousState() {
        Member m = new Member("node-join", "10.0.0.1", 7946, 8080, MemberState.ALIVE, 0);
        MembershipEvent evt = MembershipEvent.joined(this, m);

        assertNull(evt.getPreviousState());
        assertEquals(MembershipEvent.EventType.MEMBER_JOINED, evt.getEventType());
        assertEquals(m, evt.getMember());
        String str = evt.toString();
        assertTrue(str.contains("MEMBER_JOINED"));
        assertTrue(str.contains("node-join"));
    }

    // Verifies all EventType enum values.
    @Test
    void membershipEventType_shouldContainAllValues() {
        MembershipEvent.EventType[] types = MembershipEvent.EventType.values();
        assertEquals(6, types.length);
        assertNotNull(MembershipEvent.EventType.valueOf("MEMBER_JOINED"));
        assertNotNull(MembershipEvent.EventType.valueOf("MEMBER_SUSPECTED"));
        assertNotNull(MembershipEvent.EventType.valueOf("MEMBER_RECOVERED"));
        assertNotNull(MembershipEvent.EventType.valueOf("MEMBER_DEAD"));
        assertNotNull(MembershipEvent.EventType.valueOf("MEMBER_LEFT"));
        assertNotNull(MembershipEvent.EventType.valueOf("SELF_REFUTED"));
    }

    // Verifies SwimMessage.Type enum values.
    @Test
    void swimMessageType_shouldContainAllValues() {
        SwimMessage.Type[] types = SwimMessage.Type.values();
        assertEquals(3, types.length);
        assertNotNull(SwimMessage.Type.valueOf("PING"));
        assertNotNull(SwimMessage.Type.valueOf("ACK"));
        assertNotNull(SwimMessage.Type.valueOf("PING_REQ"));
    }
}

