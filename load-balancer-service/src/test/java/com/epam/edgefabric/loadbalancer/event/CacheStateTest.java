package com.epam.edgefabric.loadbalancer.event;

import com.epam.edgefabric.common.event.CacheState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CacheStateTest {

    @Test
    @DisplayName("Should have NODE_ADDED cache state")
    void shouldHaveNodeAddedCacheState() {
        assertEquals("NODE_ADDED", CacheState.NODE_ADDED.name());
    }

    @Test
    @DisplayName("Should have NODE_REMOVED cache state")
    void shouldHaveNodeRemovedCacheState() {
        assertEquals("NODE_REMOVED", CacheState.NODE_REMOVED.name());
    }

    @Test
    @DisplayName("Should have exactly 2 cache states")
    void shouldHaveExactlyTwoCacheStates() {
        assertEquals(2, CacheState.values().length);
    }

    @Test
    @DisplayName("Should parse NODE_ADDED from string")
    void shouldParseNodeAddedFromString() {
        assertEquals(CacheState.NODE_ADDED, CacheState.valueOf("NODE_ADDED"));
    }

    @Test
    @DisplayName("Should parse NODE_REMOVED from string")
    void shouldParseNodeRemovedFromString() {
        assertEquals(CacheState.NODE_REMOVED, CacheState.valueOf("NODE_REMOVED"));
    }
}

