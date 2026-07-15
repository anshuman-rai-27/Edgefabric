package com.epam.edgefabric.serviceregistry.service.cachenodeservice;

import com.epam.edgefabric.serviceregistry.event.NodeEvent;

/**
 * Abstraction for publishing node lifecycle events.
 * Decouples the registry service from any specific messaging transport (OCP).
 */
public interface NodeEventPublisher {

    void publishNodeEvent(NodeEvent event);
}

