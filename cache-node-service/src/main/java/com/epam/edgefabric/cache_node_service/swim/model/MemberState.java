package com.epam.edgefabric.cache_node_service.swim.model;

public enum MemberState {

    ALIVE(1),
    SUSPECT(2),
    DEAD(3),
    LEFT(4);

    private final int priority;

    MemberState(int priority) {
        this.priority = priority;
    }

    public int getPriority() {
        return priority;
    }

    public boolean overrides(MemberState other) {
        return this.priority > other.priority;
    }

    public boolean isActive() {
        return this == ALIVE || this == SUSPECT;
    }


    public boolean isRemoved() {
        return this == DEAD || this == LEFT;
    }
}