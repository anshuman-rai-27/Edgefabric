package com.epam.edgefabric.cache_node_service.service.wal;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests for WalManager.
 * Tests the complete WAL workflow including recovery, logging, and compaction.
 */
class WalManagerTest {

    @TempDir
    Path tempDir;

    private WalManager walManager;
    private WalWriter walWriter;
    private WalReader walReader;
    private WalCompactor walCompactor;
    private ConcurrentMap<String, CacheEntry> store;
    private String walFilePath;

    @BeforeEach
    void setUp() {
        walFilePath = tempDir.resolve("wal.log").toString();
        store = new ConcurrentHashMap<>();
        walWriter = new WalWriter(walFilePath, true);
        walReader = new WalReader(walFilePath);
        walCompactor = new WalCompactor(walReader, walWriter, 1); // 1 MB threshold
        walManager = new WalManager(walWriter, walReader, walCompactor, store);
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        // Ensure WAL resources are closed to avoid resource leaks
        if (walManager != null) {
            walManager.shutdown();
        }
        if (walWriter != null) {
            try { walWriter.close(); } catch (Exception ignored) { /* nothing to do */ }
        }
        // WalReader and WalCompactor do not implement close(), so skip closing them
    }

    @Test
    void shouldInitializeEmptyCacheWhenNoWalExists() throws IOException {
        walManager.initialize();
        assertTrue(store.isEmpty(), "Cache store should be empty after initialization with no WAL");
        assertEquals(0, walManager.getCacheEntryCount(), "Cache entry count should be zero after initialization");
    }

    @Test
    void shouldLogPutOperationSuccessfully() throws IOException {
        walManager.initialize();
        byte[] value = "test-value".getBytes();
        walManager.logPut("key1", value, "text/plain", 1L, null);
        assertEquals(1, walReader.readAll().size(), "WAL should contain one entry after logPut");
    }

    @Test
    void shouldLogDeleteOperationSuccessfully() throws IOException {
        walManager.initialize();
        walManager.logDelete("key1");
        assertEquals(1, walReader.readAll().size(), "WAL should contain one entry after logDelete");
    }

    @Test
    void shouldRecoverCacheFromWal() throws IOException {
        // First run: write some data
        walManager.initialize();
        byte[] value1 = "value1".getBytes();
        byte[] value2 = "value2".getBytes();
        walManager.logPut("key1", value1, "text/plain", 1L, null);
        walManager.logPut("key2", value2, "application/json", 2L, null);
        walManager.shutdown();
        // Simulate restart by creating new components
        store = new ConcurrentHashMap<>();
        walWriter = new WalWriter(walFilePath, true);
        walReader = new WalReader(walFilePath);
        walCompactor = new WalCompactor(walReader, walWriter, 1);
        walManager = new WalManager(walWriter, walReader, walCompactor, store);
        // Second run: recover from WAL
        walManager.initialize();
        assertEquals(2, store.size(), "Store should contain two entries after WAL recovery");
        assertTrue(store.containsKey("key1"), "Store should contain key1 after WAL recovery");
        assertTrue(store.containsKey("key2"), "Store should contain key2 after WAL recovery");
    }

    @Test
    void shouldRecoverDeletedEntriesFromWal() throws IOException {
        // First run: write and delete
        walManager.initialize();
        walManager.logPut("key1", "value".getBytes(), "text/plain", 1L, null);
        walManager.logDelete("key1");
        walManager.shutdown();
        // Second run: recover
        store = new ConcurrentHashMap<>();
        walWriter = new WalWriter(walFilePath, true);
        walReader = new WalReader(walFilePath);
        walCompactor = new WalCompactor(walReader, walWriter, 1);
        walManager = new WalManager(walWriter, walReader, walCompactor, store);
        walManager.initialize();
        assertFalse(store.containsKey("key1"), "Store should not contain key1 after WAL recovery with delete");
    }

    @Test
    void shouldHandleMultipleVersionsOfSameKey() throws IOException {
        walManager.initialize();
        walManager.logPut("key1", "v1".getBytes(), "text/plain", 1L, null);
        walManager.logPut("key1", "v2".getBytes(), "text/plain", 2L, null);
        walManager.logPut("key1", "v3".getBytes(), "text/plain", 3L, null);
        walManager.shutdown();
        store = new ConcurrentHashMap<>();
        walWriter = new WalWriter(walFilePath, true);
        walReader = new WalReader(walFilePath);
        walCompactor = new WalCompactor(walReader, walWriter, 1);
        walManager = new WalManager(walWriter, walReader, walCompactor, store);
        walManager.initialize();
        assertEquals(1, store.size(), "Store should contain only one entry for the same key after WAL recovery");
        CacheEntry entry = store.get("key1");
        assertNotNull(entry, "Cache entry for key1 should not be null");
        assertEquals(3L, entry.getVersion(), "Cache entry version should be 3 after WAL recovery");
    }

    @Test
    void shouldGetWalStatistics() throws IOException {
        walManager.initialize();
        walManager.logPut("key1", "value".getBytes(), "text/plain", 1L, null);
        var stats = walManager.getWalStats();
        assertNotNull(stats, "WAL stats should not be null");
        assertEquals(0, stats.get("cacheEntries"), "Cache entries should be zero in WAL stats before applying");
        assertTrue((Long) stats.get("walFileSize") > 0, "WAL file size should be greater than zero");
        assertTrue(stats.get("walFilePath").toString().contains("wal.log"), "WAL file path should contain 'wal.log'");
    }

    @Test
    void shouldHandleCustomTTL() throws IOException {
        walManager.initialize();
        walManager.logPut("key1", "value".getBytes(), "text/plain", 1L, 60000L);
        walManager.shutdown();
        store = new ConcurrentHashMap<>();
        walWriter = new WalWriter(walFilePath, true);
        walReader = new WalReader(walFilePath);
        walCompactor = new WalCompactor(walReader, walWriter, 1);
        walManager = new WalManager(walWriter, walReader, walCompactor, store);
        walManager.initialize();
        CacheEntry entry = store.get("key1");
        assertNotNull(entry, "Cache entry for key1 should not be null");
        assertEquals(60000L, entry.getTtl(), "Cache entry TTL should be 60000L after WAL recovery");
    }

    @Test
    void shouldGracefullyShutdown() throws IOException {
        walManager.initialize();
        walManager.logPut("key1", "value".getBytes(), "text/plain", 1L, null);
        assertDoesNotThrow(() -> walManager.shutdown(), "Shutdown should not throw any exception");
    }
}
