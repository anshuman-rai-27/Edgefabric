package com.epam.edgefabric.cache_node_service.dto;


import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class LoadBalancerRequest{
    private final byte[] data;
    private final String contentType;
    private final long version;
    private final Long customTTL;
}