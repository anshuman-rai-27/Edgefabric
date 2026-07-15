package com.epam.edgefabric.loadbalancer.dto;

import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class WriteResponse {
    private final String key;
    private final String status;
    private final String message;
    private final String timestamp;
}

