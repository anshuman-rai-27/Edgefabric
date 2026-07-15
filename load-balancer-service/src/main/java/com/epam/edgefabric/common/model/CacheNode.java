package com.epam.edgefabric.common.model;

import com.epam.edgefabric.consistenthashing.Node;
import lombok.Getter;

import java.util.Objects;

@Getter
public class CacheNode implements Node {

    private final String nodeId;
    private final String host;
    private final int port;
    private final String baseUrl;

    public CacheNode(String nodeId, String host, int port) {
        this.nodeId = nodeId;
        this.host = host;
        this.port = port;
        this.baseUrl = "http://" + host + ":" + port;
    }

    @Override
    public String getNodeId() {
        return this.nodeId;
    }

    @Override
    public String getHashRingIdentifier() {
        return this.nodeId + ":" + this.host + ":" + this.port;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof CacheNode)) return false;
        CacheNode that = (CacheNode) o;
        return Objects.equals(nodeId, that.nodeId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(nodeId);
    }
}

