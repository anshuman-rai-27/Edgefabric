package com.epam.edgefabric.common.messaging;

import com.epam.edgefabric.common.event.CacheState;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Getter;

@AllArgsConstructor
@Getter
public class MqttNodeEventPayload {
    @JsonProperty("eventType")
    private final CacheState cacheState;
    private final String nodeId;
    private final String host;
    private final int port;

    public MqttNodeEventPayload() {
        this.cacheState = null;
        this.nodeId = null;
        this.host = null;
        this.port = -1;
    }
}

