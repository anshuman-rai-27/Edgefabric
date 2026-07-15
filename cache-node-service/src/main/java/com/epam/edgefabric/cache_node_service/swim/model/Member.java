package com.epam.edgefabric.cache_node_service.swim.model;


import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;


public class Member implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String nodeId;
    private String address;
    private int swimPort;
    private int httpPort;
    private MemberState state;
    private int incarnation;

    private long lastStateChange;


    public Member() {
        // Default constructor for Jackson deserialization
    }

    public Member(String nodeId, String address, int swimPort,
                  int httpPort, MemberState state, int incarnation) {
        this.nodeId = nodeId;
        this.address = address;
        this.swimPort = swimPort;
        this.httpPort = httpPort;
        this.state = state;
        this.incarnation = incarnation;
        this.lastStateChange = System.currentTimeMillis();
    }

    public String swimAddress() {
        return address + ":" + swimPort;
    }

    public String httpBaseUrl() {
        return "http://" + address + ":" + httpPort;
    }

    public Member copy() {
        Member copy = new Member(nodeId, address, swimPort,
                httpPort, state, incarnation);
        copy.lastStateChange = this.lastStateChange;
        return copy;
    }

    public MemberUpdate toUpdate() {
        return new MemberUpdate(nodeId, address, swimPort,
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
        this.lastStateChange = System.currentTimeMillis();
    }

    public int getIncarnation() {
        return incarnation;
    }

    public void setIncarnation(int incarnation) {
        this.incarnation = incarnation;
    }

    public long getLastStateChange() {
        return lastStateChange;
    }

    public void setLastStateChange(long lastStateChange) {
        this.lastStateChange = lastStateChange;
    }


    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        Member member = (Member) o;
        return Objects.equals(nodeId, member.nodeId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(nodeId);
    }

    @Override
    public String toString() {
        return "Member{" +
                "nodeId='" + nodeId + '\'' +
                ", address='" + address + '\'' +
                ", swimPort=" + swimPort +
                ", httpPort=" + httpPort +
                ", state=" + state +
                ", incarnation=" + incarnation +
                '}';
    }
}
