package com.epam.edgefabric.serviceregistry.event;


import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class NodeEvent {
    private final EventType eventType;
    private final String nodeId;
    private final String host;
    private final Integer port;
}
