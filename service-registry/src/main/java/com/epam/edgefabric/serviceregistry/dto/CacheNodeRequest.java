package com.epam.edgefabric.serviceregistry.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * Payload sent by a cache node when it registers itself with the
 * Service Registry via POST /api/v1/cache-nodes.
 */
@AllArgsConstructor
@NoArgsConstructor
@Getter
public class CacheNodeRequest {

    @NotBlank(message = "nodeId must not be blank")
    private String nodeId;

    @NotBlank(message = "host must not be blank")
    private String host;

    @NotNull(message = "port must not be null")
    @Min(value = 1,     message = "port must be >= 1")
    @Max(value = 65535, message = "port must be <= 65535")
    private Integer port;

    @Min(value = 0, message = "incarnation must be >= 0")
    private Integer incarnation;

    public CacheNodeRequest(String nodeId, String host, Integer port) {
        this(nodeId, host, port, 0);
    }
}