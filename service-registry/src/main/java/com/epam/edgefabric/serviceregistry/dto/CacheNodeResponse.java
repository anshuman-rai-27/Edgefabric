package com.epam.edgefabric.serviceregistry.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class CacheNodeResponse {
    private final String nodeId;
    private final String host;
    private final int port;
}