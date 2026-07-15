package com.epam.edgefabric.serviceregistry.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * Lightweight request payload for node deregistration (ISP).
 * Contains {@code nodeId} and optional {@code incarnation}. Unlike
 * {@link CacheNodeRequest}, host and port are not required for removal.
 * When incarnation is supplied, stale removals can be rejected.
 */
@Getter
@AllArgsConstructor
@NoArgsConstructor
public class NodeDeregistrationRequest {

    @NotBlank(message = "nodeId must not be blank")
    private String nodeId;

    private Integer incarnation;

    public NodeDeregistrationRequest(String nodeId) {
        this(nodeId, null);
    }
}

