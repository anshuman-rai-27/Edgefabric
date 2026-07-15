package com.epam.edgefabric.cache_node_service.service.event;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;

class NoOpCacheEventPublisherTest {

    private NoOpCacheEventPublisher publisher;

    @BeforeEach
    void setUp() {
        publisher = new NoOpCacheEventPublisher();
    }

    // publishChange — no-op, must not throw
    @Test
    void publishChange_shouldDoNothingAndNotThrow() {
        CacheEntry entry = mock(CacheEntry.class);
        assertThatCode(() -> publisher.publishChange("key1", entry)).doesNotThrowAnyException();
    }

    // publishChange — null arguments do not cause NPE
    @Test
    void publishChange_shouldHandleNullArguments() {
        assertThatCode(() -> publisher.publishChange(null, null)).doesNotThrowAnyException();
    }

    // publishRemovals — no-op, must not throw
    @Test
    void publishRemovals_shouldDoNothingAndNotThrow() {
        assertThatCode(() -> publisher.publishRemovals(Set.of("k1", "k2"))).doesNotThrowAnyException();
    }

    // publishRemovals — empty set does not throw
    @Test
    void publishRemovals_shouldHandleEmptySet() {
        assertThatCode(() -> publisher.publishRemovals(Set.of())).doesNotThrowAnyException();
    }

    // publishStoreSnapshot — no-op, must not throw
    @Test
    void publishStoreSnapshot_shouldDoNothingAndNotThrow() {
        CacheEntry entry = mock(CacheEntry.class);
        assertThatCode(() -> publisher.publishStoreSnapshot(Map.of("k", entry))).doesNotThrowAnyException();
    }

    // publishStoreSnapshot — empty map does not throw
    @Test
    void publishStoreSnapshot_shouldHandleEmptyMap() {
        assertThatCode(() -> publisher.publishStoreSnapshot(Map.of())).doesNotThrowAnyException();
    }
}
