package com.epam.edgefabric.cache_node_service.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class NodeRegistrationRequest {
    private final String nodeId;
    private final String host;
    private final int port;
    private final int incarnation;

    public NodeRegistrationRequest(String nodeId, String host, int port) {
        this(nodeId, host, port, 0);
    }
}
