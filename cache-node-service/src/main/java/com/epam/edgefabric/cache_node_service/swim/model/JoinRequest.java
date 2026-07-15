package com.epam.edgefabric.cache_node_service.swim.model;

public class JoinRequest {

    private String nodeId;
    private String address;
    private int swimPort;
    private int httpPort;

    public JoinRequest() {
    }

    public JoinRequest(String nodeId, String address,
                       int swimPort, int httpPort) {
        this.nodeId = nodeId;
        this.address = address;
        this.swimPort = swimPort;
        this.httpPort = httpPort;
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

    @Override
    public String toString() {
        return "JoinRequest{" +
                "nodeId='" + nodeId + '\'' +
                ", address='" + address + '\'' +
                ", swimPort=" + swimPort +
                ", httpPort=" + httpPort +
                '}';
    }
}