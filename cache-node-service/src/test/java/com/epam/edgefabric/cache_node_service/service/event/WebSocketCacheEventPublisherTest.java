package com.epam.edgefabric.cache_node_service.service.event;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.service.websocket.MessageTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

@DisplayName("WebSocketCacheEventPublisher")
class WebSocketCacheEventPublisherTest {

    private MessageTemplate messagingTemplate;
    private WebSocketCacheEventPublisher publisher;

    @BeforeEach
    void setUp() {
        messagingTemplate = mock(MessageTemplate.class);
        publisher = new WebSocketCacheEventPublisher(messagingTemplate);
    }

    @Test
    @DisplayName("Should send store snapshot to /topic/cache")
    void publishStoreSnapshot_ShouldDelegateToMessageTemplate() {
        Map<String, CacheEntry> store = new ConcurrentHashMap<>();
        store.put("k", new CacheEntry.Builder()
                .key("k")
                .value("v".getBytes())
                .contentType("text/plain")
                .version(1L)
                .ttl(1000L)
                .timeProvider(System::currentTimeMillis)
                .build());

        publisher.publishStoreSnapshot(store);

        verify(messagingTemplate).convertAndSend("/topic/cache", store);
    }

    @Test
    @DisplayName("Should send empty store snapshot")
    void publishStoreSnapshot_EmptyStore_ShouldDelegateToMessageTemplate() {
        Map<String, CacheEntry> store = new ConcurrentHashMap<>();

        publisher.publishStoreSnapshot(store);

        verify(messagingTemplate).convertAndSend("/topic/cache", store);
    }

    @Test
    @DisplayName("Should throw NullPointerException when constructed with null MessageTemplate")
    void constructor_NullMessageTemplate_ShouldThrow() {
        assertThrows(NullPointerException.class, () -> new WebSocketCacheEventPublisher(null));
    }
}

