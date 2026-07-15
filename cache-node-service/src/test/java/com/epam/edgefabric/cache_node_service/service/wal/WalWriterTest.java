package com.epam.edgefabric.cache_node_service.service.wal;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WalWriterTest {

    @TempDir
    Path tempDir;

    private WalWriter walWriter;
    private String walFilePath;

    @BeforeEach
    void setUp() throws IOException {
        walFilePath = tempDir.resolve("wal.log").toString();
        walWriter = new WalWriter(walFilePath, true);
        walWriter.open();
    }

    @AfterEach
    void tearDown() {
        walWriter.close();
    }

    // ──────────────────────────────────────────────
    // Open
    // ──────────────────────────────────────────────

    @Test
    void shouldCreateWalFileOnOpen() {
        assertTrue(Files.exists(Path.of(walFilePath)));
    }

    @Test
    void shouldCreateParentDirectoriesOnOpen() throws IOException {
        String nestedPath = tempDir.resolve("subdir/nested/wal.log").toString();
        WalWriter nestedWriter = new WalWriter(nestedPath, true);
        nestedWriter.open();

        assertTrue(Files.exists(Path.of(nestedPath)));
        nestedWriter.close();
    }

    // ──────────────────────────────────────────────
    // Append
    // ──────────────────────────────────────────────

    @Test
    void shouldAppendSingleEntry() throws IOException {
        WalEntry entry = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("value1".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build();

        walWriter.append(entry);

        List<String> lines = Files.readAllLines(Path.of(walFilePath));
        assertEquals(1, lines.size());
    }

    @Test
    void shouldAppendMultipleEntries() throws IOException {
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
                .sequenceNumber(2L)
                .timestamp(2000L)
                .operationType(WalOperationType.PUT)
                .key("key2")
                .value("value2".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build();
        WalEntry entry3 = new WalEntry.Builder()
                .sequenceNumber(3L)
                .timestamp(3000L)
                .operationType(WalOperationType.DELETE)
                .key("key1")
                .version(2L)
                .build();

        walWriter.append(entry1);
        walWriter.append(entry2);
        walWriter.append(entry3);

        List<String> lines = Files.readAllLines(Path.of(walFilePath));
        assertEquals(3, lines.size());
    }

    @Test
    void shouldWriteDeserializableContent() throws IOException {
        WalEntry original = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("value1".getBytes())
                .contentType("text/plain")
                .version(1L)
                .customTTL(60000L)
                .build();

        walWriter.append(original);

        List<String> lines = Files.readAllLines(Path.of(walFilePath));
        WalEntry deserialized = WalEntry.deserialize(lines.get(0));

        assertEquals(original.getKey(), deserialized.getKey());
        assertTrue(deserialized.isValid());
    }

    @Test
    void shouldThrowWhenWriterNotOpen() {
        walWriter.close();

        WalEntry entry = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("value1".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build();

        assertThrows(IllegalStateException.class, () -> walWriter.append(entry));
    }

    // ──────────────────────────────────────────────
    // Sequence Number
    // ──────────────────────────────────────────────

    @Test
    void shouldStartSequenceFromOne() {
        assertEquals(1L, walWriter.nextSequenceNumber());
    }

    @Test
    void shouldIncrementSequence() {
        assertEquals(1L, walWriter.nextSequenceNumber());
        assertEquals(2L, walWriter.nextSequenceNumber());
        assertEquals(3L, walWriter.nextSequenceNumber());
    }

    @Test
    void shouldInitializeSequenceFromLastKnown() {
        walWriter.initializeSequence(50);

        assertEquals(51L, walWriter.nextSequenceNumber());
        assertEquals(52L, walWriter.nextSequenceNumber());
    }

    // ──────────────────────────────────────────────
    // File Size
    // ──────────────────────────────────────────────

    @Test
    void shouldReturnZeroSizeForEmptyFile() throws IOException {
        assertEquals(0, walWriter.getFileSize());
    }

    @Test
    void shouldIncreaseSizeAfterAppend() throws IOException {
        long sizeBefore = walWriter.getFileSize();

        WalEntry entry = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("value1".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build();
        walWriter.append(entry);

        long sizeAfter = walWriter.getFileSize();
        assertTrue(sizeAfter > sizeBefore);
    }

    // ──────────────────────────────────────────────
    // Close
    // ──────────────────────────────────────────────

    @Test
    void shouldCloseWithoutError() {
        assertDoesNotThrow(() -> walWriter.close());
    }

    @Test
    void shouldHandleDoubleClose() {
        walWriter.close();
        assertDoesNotThrow(() -> walWriter.close());
    }
}
