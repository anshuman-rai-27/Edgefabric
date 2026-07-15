package com.epam.edgefabric.serviceregistry.model.cachenodemodel;

import lombok.Builder;
import lombok.Getter;

/**
 * Represents a cache node registered with the Service Registry.
 * Nodes self-register on startup and deregister (or are evicted by peers
 * via gossip) on departure.
 */
@Getter
@Builder
public class CacheNodeRecord {
    private final String nodeId;
    private final String host;
    private final Integer port;
    private final long incarnation;
}
