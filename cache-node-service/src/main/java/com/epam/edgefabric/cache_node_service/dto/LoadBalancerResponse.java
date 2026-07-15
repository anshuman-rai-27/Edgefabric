package com.epam.edgefabric.cache_node_service.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class LoadBalancerResponse {
    private final byte[] data;
    private final String contentType;
    private final int statusCode;
    private final long timestamp;
}