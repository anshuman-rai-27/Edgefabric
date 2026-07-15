package com.epam.edgefabric.cache_node_service.model;

import com.epam.edgefabric.cache_node_service.exception.KeyValueException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CacheEntryTest {

    private void buildEntryWithNullKey() {
        new CacheEntry.Builder()
                .key(null)
                .value(new byte[10])
                .contentType("text/plain")
                .timeProvider(System::currentTimeMillis)
                .build();
    }

    @Test
    void testEstimatedSize() {

        byte[] value = new byte[10];
        CacheEntry entry=new CacheEntry.Builder()
                .key("key")
                .value(value)
                .contentType("text/plain")
                .timeProvider(System::currentTimeMillis)
                .build();

        long size = entry.estimatedSize();

        assertTrue(size > 0);
    }

    @Test
    void testEstimatedSize_NullKey_ThrowsKeyValueException() {
        assertThrows(KeyValueException.class, this::buildEntryWithNullKey);
    }

    @Test
    void testEstimatedSize_NullContentType() {
        CacheEntry entry=new CacheEntry.Builder()
                .key("key")
                .value(new byte[10])
                .contentType(null)
                .timeProvider(System::currentTimeMillis)
                .build();

        long size = entry.estimatedSize();

        assertTrue(size > 0);
    }
}
