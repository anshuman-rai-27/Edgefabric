package com.epam.edgefabric.cache_node_service.swim.event;

import com.epam.edgefabric.cache_node_service.swim.model.Member;
import com.epam.edgefabric.cache_node_service.swim.model.MemberState;
import org.springframework.context.ApplicationEvent;

public class MembershipEvent extends ApplicationEvent {

    public enum EventType {
        MEMBER_JOINED,
        MEMBER_SUSPECTED,
        MEMBER_RECOVERED,
        MEMBER_DEAD,
        MEMBER_LEFT,
        SELF_REFUTED
    }

    private final EventType eventType;
    private final Member member;
    private final MemberState previousState;

    public MembershipEvent(Object source, EventType eventType,
                           Member member, MemberState previousState) {
        super(source);
        this.eventType = eventType;
        this.member = member;
        this.previousState = previousState;
    }

    public static MembershipEvent joined(Object source, Member member) {
        return new MembershipEvent(source, EventType.MEMBER_JOINED, member, null);
    }

    public static MembershipEvent suspected(Object source, Member member) {
        return new MembershipEvent(source, EventType.MEMBER_SUSPECTED, member, MemberState.ALIVE);
    }

    public static MembershipEvent recovered(Object source, Member member) {
        return new MembershipEvent(source, EventType.MEMBER_RECOVERED, member, MemberState.SUSPECT);
    }

    public static MembershipEvent dead(Object source, Member member) {
        return new MembershipEvent(source, EventType.MEMBER_DEAD, member, MemberState.SUSPECT);
    }

    public static MembershipEvent left(Object source, Member member) {
        return new MembershipEvent(source, EventType.MEMBER_LEFT, member, MemberState.ALIVE);
    }

    public static MembershipEvent selfRefuted(Object source, Member member) {
        return new MembershipEvent(source, EventType.SELF_REFUTED, member, MemberState.SUSPECT);
    }

    public EventType getEventType() {
        return eventType;
    }

    public Member getMember() {
        return member;
    }

    public MemberState getPreviousState() {
        return previousState;
    }

    @Override
    public String toString() {
        return "MembershipEvent{" +
                "type=" + eventType +
                ", node=" + member.getNodeId() +
                ", " + previousState + " → " + member.getState() +
                '}';
    }
}
