package com.epam.edgefabric.cache_node_service.service.wal;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WalOperationTypeTest {

    @Test
    void shouldHavePutValue() {
        assertEquals("PUT", WalOperationType.PUT.name());
    }

    @Test
    void shouldHaveDeleteValue() {
        assertEquals("DELETE", WalOperationType.DELETE.name());
    }

    @Test
    void shouldHaveExactlyTwoValues() {
        assertEquals(2, WalOperationType.values().length);
    }
}