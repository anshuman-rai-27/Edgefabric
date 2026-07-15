package com.epam.edgefabric.cache_node_service.service.websocket;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "cache.websocket.enabled", havingValue = "true", matchIfMissing = true)
public class MessageTemplateImpl implements MessageTemplate {
    private final SimpMessagingTemplate simpMessagingTemplate;

    public MessageTemplateImpl(SimpMessagingTemplate simpMessagingTemplate) {
        this.simpMessagingTemplate = simpMessagingTemplate;
    }
    @Override
    public void convertAndSend(String destination, Object payload) {
        simpMessagingTemplate.convertAndSend(destination, payload);
    }
}
