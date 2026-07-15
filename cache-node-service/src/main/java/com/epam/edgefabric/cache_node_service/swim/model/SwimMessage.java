package com.epam.edgefabric.cache_node_service.swim.model;

import java.util.ArrayList;
import java.util.List;
public class SwimMessage {
    public enum Type {
        PING,
        ACK,
        PING_REQ
    }

    private Type type;
    private long sequenceNumber;
    private String senderNodeId;
    private String senderAddress;
    private int senderSwimPort;

    private String targetNodeId;
    private String targetAddress;
    private int targetSwimPort;

    private String requesterAddress;
    private int requesterSwimPort;

    private List<MemberUpdate> piggyback = new ArrayList<>();

    public SwimMessage() {
        // Default constructor for Jackson
    }

    public static SwimMessage createPing(long seqNo, String senderNodeId,
                                         String senderAddress, int senderSwimPort,
                                         List<MemberUpdate> piggyback) {
        SwimMessage msg = new SwimMessage();
        msg.type = Type.PING;
        msg.sequenceNumber = seqNo;
        msg.senderNodeId = senderNodeId;
        msg.senderAddress = senderAddress;
        msg.senderSwimPort = senderSwimPort;
        msg.piggyback = piggyback != null ? piggyback : new ArrayList<>();
        return msg;
    }

    public static SwimMessage createAck(long seqNo, String senderNodeId,
                                        String senderAddress, int senderSwimPort,
                                        List<MemberUpdate> piggyback) {
        SwimMessage msg = new SwimMessage();
        msg.type = Type.ACK;
        msg.sequenceNumber = seqNo;
        msg.senderNodeId = senderNodeId;
        msg.senderAddress = senderAddress;
        msg.senderSwimPort = senderSwimPort;
        msg.piggyback = piggyback != null ? piggyback : new ArrayList<>();
        return msg;
    }

    public static SwimMessage createPingReq(long seqNo,
                                            String senderNodeId,
                                            String senderAddress,
                                            int senderSwimPort,
                                            Member target,
                                            List<MemberUpdate> piggyback) {
        SwimMessage msg = new SwimMessage();
        msg.type = Type.PING_REQ;
        msg.sequenceNumber = seqNo;
        msg.senderNodeId = senderNodeId;
        msg.senderAddress = senderAddress;
        msg.senderSwimPort = senderSwimPort;
        msg.targetNodeId = target.getNodeId();
        msg.targetAddress = target.getAddress();
        msg.targetSwimPort = target.getSwimPort();
        msg.requesterAddress = senderAddress;
        msg.requesterSwimPort = senderSwimPort;
        msg.piggyback = piggyback != null ? piggyback : new ArrayList<>();
        return msg;
    }


    public Type getType() {
        return type;
    }

    public void setType(Type type) {
        this.type = type;
    }

    public long getSequenceNumber() {
        return sequenceNumber;
    }

    public void setSequenceNumber(long sequenceNumber) {
        this.sequenceNumber = sequenceNumber;
    }

    public String getSenderNodeId() {
        return senderNodeId;
    }

    public void setSenderNodeId(String senderNodeId) {
        this.senderNodeId = senderNodeId;
    }

    public String getSenderAddress() {
        return senderAddress;
    }

    public void setSenderAddress(String senderAddress) {
        this.senderAddress = senderAddress;
    }

    public int getSenderSwimPort() {
        return senderSwimPort;
    }

    public void setSenderSwimPort(int senderSwimPort) {
        this.senderSwimPort = senderSwimPort;
    }

    public String getTargetNodeId() {
        return targetNodeId;
    }

    public void setTargetNodeId(String targetNodeId) {
        this.targetNodeId = targetNodeId;
    }

    public String getTargetAddress() {
        return targetAddress;
    }

    public void setTargetAddress(String targetAddress) {
        this.targetAddress = targetAddress;
    }

    public int getTargetSwimPort() {
        return targetSwimPort;
    }

    public void setTargetSwimPort(int targetSwimPort) {
        this.targetSwimPort = targetSwimPort;
    }

    public String getRequesterAddress() {
        return requesterAddress;
    }

    public void setRequesterAddress(String requesterAddress) {
        this.requesterAddress = requesterAddress;
    }

    public int getRequesterSwimPort() {
        return requesterSwimPort;
    }

    public void setRequesterSwimPort(int requesterSwimPort) {
        this.requesterSwimPort = requesterSwimPort;
    }

    public List<MemberUpdate> getPiggyback() {
        return piggyback;
    }

    public void setPiggyback(List<MemberUpdate> piggyback) {
        this.piggyback = piggyback;
    }

    @Override
    public String toString() {
        return "SwimMessage{" +
                "type=" + type +
                ", seq=" + sequenceNumber +
                ", from='" + senderNodeId + '\'' +
                ", piggyback=" + piggyback.size() + " updates" +
                '}';
    }
}
