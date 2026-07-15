package com.epam.edgefabric.common.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;

@AllArgsConstructor
@Getter
public class RegisteredCacheNodeResponse {
    private final String nodeId;
    private final String host;
    private final int port;
}

