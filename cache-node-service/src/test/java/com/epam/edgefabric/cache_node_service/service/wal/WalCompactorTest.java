package com.epam.edgefabric.cache_node_service.service.wal;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WalCompactorTest {

    @TempDir
    Path tempDir;

    private WalWriter walWriter;
    private WalReader walReader;
    private WalCompactor walCompactor;

    @BeforeEach
    void setUp() throws IOException {
        String walFilePath = tempDir.resolve("wal.log").toString();
        walWriter = new WalWriter(walFilePath, true);
        walWriter.open();
        walReader = new WalReader(walFilePath);
        walCompactor = new WalCompactor(walReader, walWriter, 1); // 1 MB threshold
    }

    @AfterEach
    void tearDown() {
        walWriter.close();
    }

    // ──────────────────────────────────────────────
    // Compaction needed check
    // ──────────────────────────────────────────────

    @Test
    void shouldNotNeedCompactionForEmptyFile() {
        assertFalse(walCompactor.isCompactionNeeded());
    }

    @Test
    void shouldNotNeedCompactionBelowThreshold() throws IOException {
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

        assertFalse(walCompactor.isCompactionNeeded());
    }

    @Test
    void shouldLogWhenCompactionNeededAboveThreshold() throws IOException {
        // Create large entries to exceed 1 MB threshold - this will trigger logging
        for (int i = 0; i < 100; i++) {
            walWriter.append(new WalEntry.Builder()
                    .sequenceNumber(i)
                    .timestamp(System.currentTimeMillis())
                    .operationType(WalOperationType.PUT)
                    .key("large-key-" + i)
                    .value(new byte[12000]) // 12KB per entry
                    .contentType("text/plain")
                    .version(i)
                    .build());
        }

        // This should return true and trigger the logging statement
        assertTrue(walCompactor.isCompactionNeeded());
    }

    @Test
    void shouldHandleIOExceptionInIsCompactionNeeded() {
        // Close the writer to simulate IOException
        walWriter.close();

        // isCompactionNeeded should catch IOException and return false
        assertFalse(walCompactor.isCompactionNeeded());
    }

    // ──────────────────────────────────────────────
    // Compact empty file
    // ──────────────────────────────────────────────

    @Test
    void shouldHandleCompactionOfEmptyFile() throws IOException {
        walCompactor.compact();

        List<WalEntry> entries = walReader.readAll();
        assertTrue(entries.isEmpty());
    }

    // ──────────────────────────────────────────────
    // Compact duplicate keys
    // ──────────────────────────────────────────────

    @Test
    void shouldKeepOnlyLatestPutPerKey() throws IOException {
        walWriter.append(new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("first".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build());
        walWriter.append(new WalEntry.Builder()
                .sequenceNumber(2L)
                .timestamp(2000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("second".getBytes())
                .contentType("text/plain")
                .version(2L)
                .build());
        walWriter.append(new WalEntry.Builder()
                .sequenceNumber(3L)
                .timestamp(3000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("third".getBytes())
                .contentType("text/plain")
                .version(3L)
                .build());

        walCompactor.compact();

        List<WalEntry> entries = walReader.readAll();
        assertEquals(1, entries.size());
        assertArrayEquals("third".getBytes(), entries.getFirst().getValue());
    }

    // ──────────────────────────────────────────────
    // Compact with delete
    // ──────────────────────────────────────────────

    @Test
    void shouldRemoveKeyWhenDeleteIsLatest() throws IOException {
        walWriter.append(new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("value1".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build());
        walWriter.append(new WalEntry.Builder()
                .sequenceNumber(2L)
                .timestamp(2000L)
                .operationType(WalOperationType.DELETE)
                .key("key1")
                .version(2L)
                .build());

        walCompactor.compact();

        List<WalEntry> entries = walReader.readAll();
        assertTrue(entries.isEmpty());
    }

    // ──────────────────────────────────────────────
    // Compact with multiple keys
    // ──────────────────────────────────────────────

    @Test
    void shouldKeepLatestEntryForEachKey() throws IOException {
        walWriter.append(new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("v1".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build());
        walWriter.append(new WalEntry.Builder()
                .sequenceNumber(2L)
                .timestamp(2000L)
                .operationType(WalOperationType.PUT)
                .key("key2")
                .value("v2".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build());
        walWriter.append(new WalEntry.Builder()
                .sequenceNumber(3L)
                .timestamp(3000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("v1-updated".getBytes())
                .contentType("text/plain")
                .version(2L)
                .build());
        walWriter.append(new WalEntry.Builder()
                .sequenceNumber(4L)
                .timestamp(4000L)
                .operationType(WalOperationType.PUT)
                .key("key3")
                .value("v3".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build());
        walWriter.append(new WalEntry.Builder()
                .sequenceNumber(5L)
                .timestamp(5000L)
                .operationType(WalOperationType.DELETE)
                .key("key2")
                .version(2L)
                .build());

        walCompactor.compact();

        List<WalEntry> entries = walReader.readAll();
        assertEquals(2, entries.size());

        assertEquals("key1", entries.get(0).getKey());
        assertArrayEquals("v1-updated".getBytes(), entries.get(0).getValue());

        assertEquals("key3", entries.get(1).getKey());
        assertArrayEquals("v3".getBytes(), entries.get(1).getValue());
    }

    // ──────────────────────────────────────────────
    // Compact reduces file size
    // ──────────────────────────────────────────────

    @Test
    void shouldReduceFileSizeAfterCompaction() throws IOException {
        for (int i = 0; i < 100; i++) {
            walWriter.append(new WalEntry.Builder()
                    .sequenceNumber(i)
                    .timestamp(System.currentTimeMillis())
                    .operationType(WalOperationType.PUT)
                    .key("same-key")
                    .value(("value-" + i).getBytes())
                    .contentType("text/plain")
                    .version(i)
                    .build());
        }

        long sizeBefore = walWriter.getFileSize();

        walCompactor.compact();

        long sizeAfter = walWriter.getFileSize();
        assertTrue(sizeAfter < sizeBefore);

        List<WalEntry> entries = walReader.readAll();
        assertEquals(1, entries.size());
    }

    // ──────────────────────────────────────────────
    // compactIfNeeded
    // ──────────────────────────────────────────────

    @Test
    void shouldNotCompactWhenBelowThreshold() throws IOException {
        walWriter.append(new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("value1".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build());
        walWriter.append(new WalEntry.Builder()
                .sequenceNumber(2L)
                .timestamp(2000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("value2".getBytes())
                .contentType("text/plain")
                .version(2L)
                .build());

        walCompactor.compactIfNeeded();

        // Both entries should still exist since threshold not reached
        List<WalEntry> entries = walReader.readAll();
        assertEquals(2, entries.size());
    }

    @Test
    void shouldHandleIOExceptionInCompactIfNeeded() throws IOException {
        // Add some entries first
        walWriter.append(new WalEntry.Builder()
                .sequenceNumber(1L)
                .timestamp(1000L)
                .operationType(WalOperationType.PUT)
                .key("key1")
                .value("value1".getBytes())
                .contentType("text/plain")
                .version(1L)
                .build());

        // Create large entries to exceed threshold
        for (int i = 0; i < 100; i++) {
            walWriter.append(new WalEntry.Builder()
                    .sequenceNumber(i + 1)
                    .timestamp(System.currentTimeMillis())
                    .operationType(WalOperationType.PUT)
                    .key("large-key-" + i)
                    .value(new byte[12000])
                    .contentType("text/plain")
                    .version(i)
                    .build());
        }

        // Close the writer to simulate IOException during compact
        walWriter.close();

        // compactIfNeeded should catch IOException gracefully without throwing
        assertDoesNotThrow(() -> walCompactor.compactIfNeeded());
    }
}