package com.epam.edgefabric.cache_node_service.service.wal;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WalEntryTest {

    // ──────────────────────────────────────────────
    // Construction
    // ──────────────────────────────────────────────

    @Test
    void shouldCreatePutEntry() {
        WalEntry entry = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("user:1")
                .value("Alice".getBytes())
                .contentType("text/plain")
                .version(1L)
                .customTTL(60000L)
                .build();

        assertEquals(1L, entry.getSequenceNumber());
        assertEquals(1000L, entry.getTimestamp());
        assertEquals(WalOperationType.PUT, entry.getOperationType());
        assertEquals("user:1", entry.getKey());
        assertArrayEquals("Alice".getBytes(), entry.getValue());
        assertEquals("text/plain", entry.getContentType());
        assertEquals(1L, entry.getVersion());
        assertEquals(60000L, entry.getCustomTTL());
    }

    @Test
    void shouldCreateDeleteEntry() {
        WalEntry entry = new WalEntry.Builder()
                .sequenceNumber(2L)
                .timestamp(2000L)
                .operationType(WalOperationType.DELETE)
                .key("user:1")
                .build();

        assertEquals(WalOperationType.DELETE, entry.getOperationType());
        assertNull(entry.getValue());
        assertNull(entry.getContentType());
        assertNull(entry.getCustomTTL());
    }

    @Test
    void shouldComputeChecksumAutomatically() {
        WalEntry entry = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("user:1")
                .value("Alice".getBytes())
                .contentType("text/plain")
                .version(1L)
                .customTTL(60000L)
                .build();

        assertTrue(entry.getChecksum() > 0);
    }

    // ──────────────────────────────────────────────
    // Serialization & Deserialization
    // ──────────────────────────────────────────────

    @Test
    void shouldSerializeAndDeserializePutEntry() {
        WalEntry original = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("user:1")
                .value("Alice".getBytes())
                .contentType("text/plain")
                .version(1L)
                .customTTL(60000L)
                .build();

        String serialized = original.serialize();
        WalEntry deserialized = WalEntry.deserialize(serialized);

        assertEquals(original.getSequenceNumber(), deserialized.getSequenceNumber());
        assertEquals(original.getTimestamp(), deserialized.getTimestamp());
        assertEquals(original.getOperationType(), deserialized.getOperationType());
        assertEquals(original.getKey(), deserialized.getKey());
        assertArrayEquals(original.getValue(), deserialized.getValue());
        assertEquals(original.getContentType(), deserialized.getContentType());
        assertEquals(original.getVersion(), deserialized.getVersion());
        assertEquals(original.getCustomTTL(), deserialized.getCustomTTL());
        assertEquals(original.getChecksum(), deserialized.getChecksum());
    }

    @Test
    void shouldSerializeAndDeserializeDeleteEntry() {
        WalEntry original = new WalEntry.Builder()
                .sequenceNumber(5L)
                .timestamp(5000L)
                .operationType(WalOperationType.DELETE)
                .key("user:1")
                .version(3L)
                .build();

        String serialized = original.serialize();
        WalEntry deserialized = WalEntry.deserialize(serialized);

        assertEquals(original.getKey(), deserialized.getKey());
        assertEquals(WalOperationType.DELETE, deserialized.getOperationType());
        assertArrayEquals(new byte[]{}, deserialized.getValue());
        assertNull(deserialized.getContentType());
        assertNull(deserialized.getCustomTTL());
    }

    @Test
    void shouldSerializeWithNullContentType() {
        WalEntry original = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("data".getBytes())
                .version(1L)
                .customTTL(60000L)
                .build();

        String serialized = original.serialize();
        WalEntry deserialized = WalEntry.deserialize(serialized);

        assertNull(deserialized.getContentType());
        assertArrayEquals("data".getBytes(), deserialized.getValue());
    }

    @Test
    void shouldSerializeWithNullCustomTTL() {
        WalEntry original = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("data".getBytes())
                .contentType("application/json")
                .version(1L)
                .build();

        String serialized = original.serialize();
        WalEntry deserialized = WalEntry.deserialize(serialized);

        assertNull(deserialized.getCustomTTL());
        assertEquals("application/json", deserialized.getContentType());
    }

    @Test
    void shouldHandleBinaryValue() {
        byte[] binaryData = new byte[]{0, 1, 2, (byte) 255, (byte) 128, 124}; // 124 is pipe character

        WalEntry original = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("binary-key")
                .value(binaryData)
                .contentType("application/octet-stream")
                .version(1L)
                .build();

        String serialized = original.serialize();
        WalEntry deserialized = WalEntry.deserialize(serialized);

        assertArrayEquals(binaryData, deserialized.getValue());
    }

    @Test
    void shouldThrowExceptionForInvalidFormat() {
        String invalidLine = "1|2|PUT";

        assertThrows(IllegalArgumentException.class, () -> WalEntry.deserialize(invalidLine));
    }

    // ──────────────────────────────────────────────
    // Checksum Validation
    // ──────────────────────────────────────────────

    @Test
    void shouldBeValidWhenChecksumMatches() {
        WalEntry entry = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("value1".getBytes())
                .contentType("text/plain")
                .version(1L)
                .customTTL(60000L)
                .build();

        String serialized = entry.serialize();
        WalEntry deserialized = WalEntry.deserialize(serialized);

        assertTrue(deserialized.isValid());
    }

    @Test
    void shouldBeInvalidWhenChecksumTampered() {
        WalEntry entry = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("value1".getBytes())
                .contentType("text/plain")
                .version(1L)
                .customTTL(60000L)
                .build();

        String serialized = entry.serialize();


        String tampered = serialized.substring(0, serialized.lastIndexOf('|') + 1) + "9999999";
        WalEntry deserialized = WalEntry.deserialize(tampered);

        assertFalse(deserialized.isValid());
    }

    @Test
    void shouldProduceDifferentChecksumsForDifferentEntries() {
        WalEntry entry1 = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("value1".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build();

        WalEntry entry2 = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("value2".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build();

        assertNotEquals(entry1.getChecksum(), entry2.getChecksum());
    }
}