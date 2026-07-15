package com.epam.edgefabric.cache_node_service.swim.model;

import java.util.ArrayList;
import java.util.List;

public class JoinResponse {

    private boolean accepted;

    private String message;

    private List<MemberUpdate> members = new ArrayList<>();


    public JoinResponse() {
    }

    public JoinResponse(boolean accepted, String message,
                        List<MemberUpdate> members) {
        this.accepted = accepted;
        this.message = message;
        this.members = members != null ? members : new ArrayList<>();
    }

    public static JoinResponse success(List<MemberUpdate> members) {
        return new JoinResponse(true,
                "Welcome to the cluster", members);
    }

    public static JoinResponse rejected(String reason) {
        return new JoinResponse(false, reason, new ArrayList<>());
    }

    public boolean isAccepted() {
        return accepted;
    }

    public void setAccepted(boolean accepted) {
        this.accepted = accepted;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public List<MemberUpdate> getMembers() {
        return members;
    }

    public void setMembers(List<MemberUpdate> members) {
        this.members = members;
    }

    @Override
    public String toString() {
        return "JoinResponse{" +
                "accepted=" + accepted +
                ", message='" + message + '\'' +
                ", members=" + members.size() +
                '}';
    }
}