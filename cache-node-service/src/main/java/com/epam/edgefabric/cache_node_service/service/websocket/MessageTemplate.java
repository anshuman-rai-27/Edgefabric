package com.epam.edgefabric.cache_node_service.service.websocket;

public interface MessageTemplate {
        void convertAndSend(String destination, Object payload);
}
