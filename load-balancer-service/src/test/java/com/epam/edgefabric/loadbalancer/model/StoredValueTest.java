package com.epam.edgefabric.loadbalancer.model;

import com.epam.edgefabric.common.model.StoredValue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("StoredValue Tests")
class StoredValueTest {

    @Test
    @DisplayName("Should set default version to 0")
    void shouldDefaultVersionToZero() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes())
                .contentType("text/plain")
                .build();

        assertEquals(0L, value.getVersion());
    }

    @Test
    @DisplayName("Should set default TTL to null")
    void shouldDefaultTtlToNull() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes())
                .contentType("text/plain")
                .build();

        assertNull(value.getTtl());
    }

    @Test
    @DisplayName("isOlderThan should return true when version is lower")
    void isOlderThan_shouldReturnTrueWhenLower() {
        StoredValue older = StoredValue.builder().data("d".getBytes()).version(1L).build();
        StoredValue newer = StoredValue.builder().data("d".getBytes()).version(5L).build();

        assertTrue(older.isOlderThan(newer));
    }

    @Test
    @DisplayName("isOlderThan should return false when version is equal")
    void isOlderThan_shouldReturnFalseWhenEqual() {
        StoredValue v1 = StoredValue.builder().data("d".getBytes()).version(5L).build();
        StoredValue v2 = StoredValue.builder().data("d".getBytes()).version(5L).build();

        assertFalse(v1.isOlderThan(v2));
    }

    @Test
    @DisplayName("isOlderThan should return false when version is higher")
    void isOlderThan_shouldReturnFalseWhenHigher() {
        StoredValue newer = StoredValue.builder().data("d".getBytes()).version(10L).build();
        StoredValue older = StoredValue.builder().data("d".getBytes()).version(5L).build();

        assertFalse(newer.isOlderThan(older));
    }

    @Test
    @DisplayName("toBuilder should copy all fields")
    void toBuilder_shouldCopyAllFields() {
        StoredValue original = StoredValue.builder()
                .data("data".getBytes())
                .contentType("text/plain")
                .version(42L)
                .ttl(30000L)
                .build();

        StoredValue copy = original.toBuilder().build();

        assertArrayEquals(original.getData(), copy.getData());
        assertEquals(original.getContentType(), copy.getContentType());
        assertEquals(original.getVersion(), copy.getVersion());
        assertEquals(original.getTtl(), copy.getTtl());
    }

    @Test
    @DisplayName("toBuilder should allow overriding specific fields")
    void toBuilder_shouldAllowOverride() {
        StoredValue original = StoredValue.builder()
                .data("data".getBytes())
                .contentType("text/plain")
                .version(1L)
                .ttl(10000L)
                .build();

        StoredValue updated = original.toBuilder()
                .version(99L)
                .ttl(60000L)
                .build();

        assertEquals(99L, updated.getVersion());
        assertEquals(60000L, updated.getTtl());

        assertArrayEquals(original.getData(), updated.getData());
        assertEquals(original.getContentType(), updated.getContentType());
    }
}