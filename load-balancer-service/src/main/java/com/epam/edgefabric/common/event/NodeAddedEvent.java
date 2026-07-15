package com.epam.edgefabric.common.event;

import com.epam.edgefabric.common.model.CacheNode;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

@Getter
public class NodeAddedEvent extends ApplicationEvent {

    private final transient CacheNode cacheNode;

    public NodeAddedEvent(Object source, CacheNode cacheNode) {
        super(source);
        this.cacheNode = cacheNode;
    }

    @Override
    public String toString() {
        return "NodeAddedEvent{cacheNode=" + cacheNode.getNodeId() +
                ", host='" + cacheNode.getHost() + "', port=" + cacheNode.getPort() + '}';
    }
}

