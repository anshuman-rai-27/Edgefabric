package com.epam.edgefabric.cache_node_service.service.websocket;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class MessageTemplateImplTest {

    @Mock
    private SimpMessagingTemplate simpMessagingTemplate;

    @InjectMocks
    private MessageTemplateImpl messageTemplate;

    // convertAndSend — delegates to SimpMessagingTemplate with destination and payload
    @Test
    void convertAndSend_shouldDelegateToSimpMessagingTemplate() {
        String destination = "/topic/cache-events";
        String payload = "cache-update";

        messageTemplate.convertAndSend(destination, payload);

        verify(simpMessagingTemplate).convertAndSend(destination, (Object) payload);
    }

    // convertAndSend — null payload is forwarded unchanged
    @Test
    void convertAndSend_shouldForwardNullPayload() {
        messageTemplate.convertAndSend("/topic/test", null);

        verify(simpMessagingTemplate).convertAndSend("/topic/test", (Object) null);
    }

    // convertAndSend — empty destination string is forwarded
    @Test
    void convertAndSend_shouldForwardEmptyDestination() {
        messageTemplate.convertAndSend("", "payload");

        verify(simpMessagingTemplate).convertAndSend("", (Object) "payload");
    }
}
