package com.epam.edgefabric.cache_node_service.service.event;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.Map;
import java.util.Set;

import static org.mockito.Mockito.*;

class ToggleAwareCacheEventPublisherTest {

    @Mock
    private CacheEventPublisher delegate;

    private WebSocketToggleService toggleService;
    private ToggleAwareCacheEventPublisher publisher;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        toggleService = new WebSocketToggleService(false);
        publisher = new ToggleAwareCacheEventPublisher(delegate, toggleService);
    }

    @Test
    void publishChange_shouldDelegate_whenEnabled() {
        toggleService.setEnabled(true);
        CacheEntry entry = mock(CacheEntry.class);

        publisher.publishChange("key1", entry);

        verify(delegate).publishChange("key1", entry);
    }

    @Test
    void publishChange_shouldSkip_whenDisabled() {
        toggleService.setEnabled(false);
        CacheEntry entry = mock(CacheEntry.class);

        publisher.publishChange("key1", entry);

        verify(delegate, never()).publishChange(anyString(), any());
    }

    @Test
    void publishRemovals_shouldDelegate_whenEnabled() {
        toggleService.setEnabled(true);
        Set<String> keys = Set.of("a", "b");

        publisher.publishRemovals(keys);

        verify(delegate).publishRemovals(keys);
    }

    @Test
    void publishRemovals_shouldSkip_whenDisabled() {
        toggleService.setEnabled(false);

        publisher.publishRemovals(Set.of("a"));

        verify(delegate, never()).publishRemovals(any());
    }

    @Test
    void publishStoreSnapshot_shouldDelegate_whenEnabled() {
        toggleService.setEnabled(true);
        Map<String, CacheEntry> store = Map.of();

        publisher.publishStoreSnapshot(store);

        verify(delegate).publishStoreSnapshot(store);
    }

    @Test
    void publishStoreSnapshot_shouldSkip_whenDisabled() {
        toggleService.setEnabled(false);

        publisher.publishStoreSnapshot(Map.of());

        verify(delegate, never()).publishStoreSnapshot(any());
    }

    @Test
    void shouldRespectRuntimeToggle() {
        CacheEntry entry = mock(CacheEntry.class);

        // Initially disabled
        publisher.publishChange("key1", entry);
        verify(delegate, never()).publishChange(anyString(), any());

        // Enable at runtime
        toggleService.setEnabled(true);
        publisher.publishChange("key2", entry);
        verify(delegate).publishChange("key2", entry);

        // Disable again
        toggleService.setEnabled(false);
        publisher.publishChange("key3", entry);
        verify(delegate, never()).publishChange(eq("key3"), any());
    }
}

