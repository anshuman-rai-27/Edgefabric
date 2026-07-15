package com.epam.edgefabric.cache_node_service.swim.model;



public class MemberUpdate {

    private String nodeId;
    private String address;
    private int swimPort;
    private int httpPort;
    private MemberState state;
    private int incarnation;


    public MemberUpdate() {
        // Default constructor for Jackson
    }

    public MemberUpdate(String nodeId, String address, int swimPort,
                        int httpPort, MemberState state, int incarnation) {
        this.nodeId = nodeId;
        this.address = address;
        this.swimPort = swimPort;
        this.httpPort = httpPort;
        this.state = state;
        this.incarnation = incarnation;
    }


    public Member toMember() {
        return new Member(nodeId, address, swimPort,
                httpPort, state, incarnation);
    }

    public String getNodeId() {
        return nodeId;
    }

    public void setNodeId(String nodeId) {
        this.nodeId = nodeId;
    }

    public String getAddress() {
        return address;
    }

    public void setAddress(String address) {
        this.address = address;
    }

    public int getSwimPort() {
        return swimPort;
    }

    public void setSwimPort(int swimPort) {
        this.swimPort = swimPort;
    }

    public int getHttpPort() {
        return httpPort;
    }

    public void setHttpPort(int httpPort) {
        this.httpPort = httpPort;
    }

    public MemberState getState() {
        return state;
    }

    public void setState(MemberState state) {
        this.state = state;
    }

    public int getIncarnation() {
        return incarnation;
    }

    public void setIncarnation(int incarnation) {
        this.incarnation = incarnation;
    }

    @Override
    public String toString() {
        return "MemberUpdate{" +
                "nodeId='" + nodeId + '\'' +
                ", state=" + state +
                ", incarnation=" + incarnation +
                '}';
    }
}
