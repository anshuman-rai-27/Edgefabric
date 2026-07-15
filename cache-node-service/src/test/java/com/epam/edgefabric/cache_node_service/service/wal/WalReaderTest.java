package com.epam.edgefabric.cache_node_service.service.wal;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WalReaderTest {

    @TempDir
    Path tempDir;

    private Path walFilePath;
    private WalReader walReader;

    @BeforeEach
    void setUp() {
        walFilePath = tempDir.resolve("wal.log");
        walReader = new WalReader(walFilePath.toString());
    }

    // ──────────────────────────────────────────────
    // No WAL file
    // ──────────────────────────────────────────────

    @Test
    void shouldReturnEmptyListWhenFileDoesNotExist() throws IOException {
        List<WalEntry> entries = walReader.readAll();

        assertTrue(entries.isEmpty());
    }

    @Test
    void shouldReturnFalseWhenFileDoesNotExist() {
        assertFalse(walReader.walFileExists());
    }

    // ──────────────────────────────────────────────
    // Empty file
    // ──────────────────────────────────────────────

    @Test
    void shouldReturnEmptyListForEmptyFile() throws IOException {
        Files.createFile(walFilePath);

        List<WalEntry> entries = walReader.readAll();

        assertTrue(entries.isEmpty());
    }

    // ──────────────────────────────────────────────
    // Valid entries
    // ──────────────────────────────────────────────

    @Test
    void shouldReadSingleValidEntry() throws IOException {
        WalEntry entry = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("value1".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build();
        writeEntriesToFile(entry);

        List<WalEntry> entries = walReader.readAll();

        assertEquals(1, entries.size());
        assertEquals("key1", entries.getFirst().getKey());
    }

    @Test
    void shouldReadMultipleValidEntries() throws IOException {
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
                .contentType("application/json")
                .version(2L)
                .customTTL(60000L)
                .build();
        WalEntry entry3 = new WalEntry.Builder()
                .sequenceNumber(3L)
                .timestamp(3000L)
                .operationType(WalOperationType.DELETE)
                .key("key1")
                .version(3L)
                .build();
        writeEntriesToFile(entry1, entry2, entry3);

        List<WalEntry> entries = walReader.readAll();

        assertEquals(3, entries.size());
        assertEquals(WalOperationType.PUT, entries.get(0).getOperationType());
        assertEquals(WalOperationType.PUT, entries.get(1).getOperationType());
        assertEquals(WalOperationType.DELETE, entries.get(2).getOperationType());
    }

    // ──────────────────────────────────────────────
    // Corrupted entries
    // ──────────────────────────────────────────────

    @Test
    void shouldSkipCorruptedLineAndReadValidOnes() throws IOException {
        WalEntry validEntry1 = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("value1".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build();
        WalEntry validEntry2 = new WalEntry.Builder()
                .sequenceNumber(3L)
                .timestamp(3000L)
                .operationType(WalOperationType.PUT)
                .key("key3")
                .value("value3".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build();

        String corruptedLine = "2|2000|PUT|key2|BROKEN";

        String content = validEntry1.serialize() + System.lineSeparator() +
                corruptedLine + System.lineSeparator() +
                validEntry2.serialize() + System.lineSeparator();

        Files.writeString(walFilePath, content, StandardCharsets.UTF_8);

        List<WalEntry> entries = walReader.readAll();

        assertEquals(2, entries.size());
        assertEquals("key1", entries.get(0).getKey());
        assertEquals("key3", entries.get(1).getKey());
    }

    @Test
    void shouldSkipEntryWithTamperedChecksum() throws IOException {
        WalEntry entry = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("value1".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build();

        String serialized = entry.serialize();
        String tampered = serialized.substring(0, serialized.lastIndexOf('|') + 1) + "9999999";

        Files.writeString(walFilePath, tampered + System.lineSeparator(), StandardCharsets.UTF_8);

        List<WalEntry> entries = walReader.readAll();

        assertTrue(entries.isEmpty());
    }

    @Test
    void shouldSkipEmptyLines() throws IOException {
        WalEntry entry = new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("value1".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build();

        String content = System.lineSeparator() +
                entry.serialize() + System.lineSeparator() +
                System.lineSeparator() +
                System.lineSeparator();

        Files.writeString(walFilePath, content, StandardCharsets.UTF_8);

        List<WalEntry> entries = walReader.readAll();

        assertEquals(1, entries.size());
    }

    // ──────────────────────────────────────────────
    // Find last sequence number
    // ──────────────────────────────────────────────

    @Test
    void shouldReturnZeroWhenNoFileExists() throws IOException {
        long lastSeq = walReader.findLastSequenceNumber();

        assertEquals(0, lastSeq);
    }

    @Test
    void shouldFindLastSequenceNumber() throws IOException {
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
                .sequenceNumber(5L)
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
                .operationType(WalOperationType.PUT)
                .key("key3")
                .value("value3".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build();
        writeEntriesToFile(entry1, entry2, entry3);

        long lastSeq = walReader.findLastSequenceNumber();

        assertEquals(5L, lastSeq);
    }

    @Test
    void shouldReturnTrueWhenFileExists() throws IOException {
        Files.createFile(walFilePath);

        assertTrue(walReader.walFileExists());
    }

    // ──────────────────────────────────────────────
    // Helper
    // ──────────────────────────────────────────────

    private void writeEntriesToFile(WalEntry... entries) throws IOException {
        StringBuilder content = new StringBuilder();
        for (WalEntry entry : entries) {
            content.append(entry.serialize()).append(System.lineSeparator());
        }
        Files.writeString(walFilePath, content.toString(), StandardCharsets.UTF_8);
    }
}