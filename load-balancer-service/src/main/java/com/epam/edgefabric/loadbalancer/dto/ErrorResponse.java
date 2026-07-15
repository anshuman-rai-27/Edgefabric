package com.epam.edgefabric.loadbalancer.dto;


import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class ErrorResponse {
    private final int status;
    private final String message;
    private final String error;
    private final String timestamp;
    private final String path;
}
