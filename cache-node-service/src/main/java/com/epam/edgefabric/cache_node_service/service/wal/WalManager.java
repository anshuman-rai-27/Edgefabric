package com.epam.edgefabric.cache_node_service.service.wal;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * WalManager orchestrates Write-Ahead Logging (WAL) operations for cache durability.
 * It manages WAL writing, reading, and compaction without using snapshots.
 * All cache operations (PUT, DELETE) are logged to the WAL before being applied to the in-memory store.
 */
public class WalManager {

    private static final Logger logger = Logger.getLogger(WalManager.class.getName());

    private final WalWriter walWriter;
    private final WalReader walReader;
    private final WalCompactor walCompactor;
    private final ConcurrentMap<String, CacheEntry> store;

    public WalManager(WalWriter walWriter, WalReader walReader, WalCompactor walCompactor,
                      ConcurrentMap<String, CacheEntry> store) {
        this.walWriter = walWriter;
        this.walReader = walReader;
        this.walCompactor = walCompactor;
        this.store = store;
    }

    /**
     * Initializes the WAL system on startup.
     * Opens the WAL writer and recovers the cache from the WAL log.
     * This is called once at application startup.
     *
     * @throws IOException if there's an error opening the WAL or reading the log
     */
    public void initialize() throws IOException {
        logger.info("Initializing WAL Manager");

        // Open the WAL writer for new entries
        walWriter.open();

        // Recover cache state from the WAL log
        recoverFromWal();

        logger.info("WAL Manager initialized successfully");
    }

    /**
     * Recovers the cache state from the WAL log.
     * Replays all WAL entries in order to restore the cache to its last known state.
     * This process:
     * 1. Reads all valid entries from the WAL
     * 2. Applies PUT operations to the store
     * 3. Applies a DELETE operations to remove entries from the store
     * 4. Initializes the sequence counter to ensure unique sequence numbers
     *
     * @throws IOException if there's an error reading the WAL file
     */
    private void recoverFromWal() throws IOException {
        if (!walReader.walFileExists()) {
            logger.info("No WAL file found. Starting with empty cache.");
            walWriter.initializeSequence(0);
            return;
        }

        logger.info("Recovering cache from WAL");
        List<WalEntry> entries = walReader.readAll();

        if (entries.isEmpty()) {
            logger.info("WAL file is empty. Starting with empty cache.");
            walWriter.initializeSequence(0);
            return;
        }

        // Replay all entries to restore cache state
        for (WalEntry entry : entries) {
            replayEntry(entry);
        }

        // Initialize sequence counter to the last sequence number + 1
        long lastSequence = entries.stream()
                .mapToLong(WalEntry::getSequenceNumber)
                .max()
                .orElse(0);

        walWriter.initializeSequence(lastSequence);

        if (logger.isLoggable(Level.INFO)) {
            logger.info(String.format("WAL recovery complete: %d entries replayed, sequence initialized to %d",
                    entries.size(), lastSequence + 1));
        }
    }

    /**
     * Replays a single WAL entry to restore cache state.
     *
     * @param entry the WAL entry to replay
     */
    private void replayEntry(WalEntry entry) {
        try {
            if (entry.getOperationType() == WalOperationType.PUT) {
                CacheEntry cacheEntry = new CacheEntry.Builder()
                        .key(entry.getKey())
                        .value(entry.getValue())
                        .contentType(entry.getContentType())
                        .version(entry.getVersion())
                        .ttl(entry.getCustomTTL()) // Use 'ttl' as per CacheEntry.Builder
                        .timeProvider(System::currentTimeMillis) // Required by builder
                        .build();
                store.put(entry.getKey(), cacheEntry);
                logger.fine(() -> String.format("Replayed PUT: key=%s, version=%d", entry.getKey(), entry.getVersion()));
            } else if (entry.getOperationType() == WalOperationType.DELETE) {
                store.remove(entry.getKey());
                logger.fine(() -> String.format("Replayed DELETE: key=%s", entry.getKey()));
            }
        } catch (Exception e) {
            if (logger.isLoggable(Level.WARNING)) {
                String msg = "Failed to replay WAL entry: " + entry.getKey();
                logger.log(Level.WARNING, msg, e);
            }
        }
    }

    /**
     * Logs a PUT operation to the WAL.
     * This should be called before the actual PUT is applied to the in-memory store.
     * If WAL write fails, the caller should handle the error appropriately.
     *
     * @param key the cache key
     * @param value the cache value (as bytes)
     * @param contentType the content type
     * @param version the version number
     * @param customTTL the custom TTL (optional)
     * @throws IOException if there's an error writing to the WAL
     */
    public void logPut(String key, byte[] value, String contentType, long version, Long customTTL)
            throws IOException {
        WalEntry entry = new WalEntry.Builder()
                .sequenceNumber(walWriter.nextSequenceNumber())
                .timestamp(System.currentTimeMillis())
                .operationType(WalOperationType.PUT)
                .key(key)
                .value(value)
                .contentType(contentType)
                .version(version)
                .customTTL(customTTL)
                .build();

        walWriter.append(entry);
        logger.fine(() -> String.format("Logged PUT: key=%s, seq=%d", key, entry.getSequenceNumber()));
    }

    /**
     * Logs a DELETE operation to the WAL.
     * This should be called before the actual DELETE is applied to the in-memory store.
     * If WAL write fails, the caller should handle the error appropriately.
     *
     * @param key the cache key to delete
     * @throws IOException if there's an error writing to the WAL
     */
    public void logDelete(String key) throws IOException {
        WalEntry entry = new WalEntry.Builder()
                .sequenceNumber(walWriter.nextSequenceNumber())
                .timestamp(System.currentTimeMillis())
                .operationType(WalOperationType.DELETE)
                .key(key)
                .value(new byte[]{})
                .contentType(null)
                .version(0)
                .customTTL(null)
                .build();

        walWriter.append(entry);
        logger.fine(() -> String.format("Logged DELETE: key=%s, seq=%d", key, entry.getSequenceNumber()));
    }

    /**
     * Checks if WAL compaction is needed and performs it if necessary.
     * This is typically called periodically or based on certain thresholds.
     * Compaction removes duplicate entries by keeping only the latest version of each key.
     */
    public void compactIfNeeded() {
        walCompactor.compactIfNeeded();
    }

    /**
     * Gets the current file size of the WAL.
     *
     * @return the file size in bytes, or 0 if an error occurs
     */
    public long getWalFileSize() {
        try {
            return walWriter.getFileSize();
        } catch (IOException e) {
            logger.log(Level.WARNING, "Failed to get WAL file size", e);
            return 0;
        }
    }

    /**
     * Gracefully shuts down the WAL manager.
     * Closes the WAL writer and ensures all data is persisted.
     */
    public void shutdown() {
        logger.info("Shutting down WAL Manager");
        walWriter.close();
    }

    /**
     * Gets the total number of entries currently in the cache store.
     *
     * @return the number of cache entries
     */
    public int getCacheEntryCount() {
        return store.size();
    }

    /**
     * Gets information about the current WAL state.
     * Useful for monitoring and debugging.
     *
     * @return a map containing WAL statistics
     */
    public Map<String, Object> getWalStats() {
        return Map.of(
                "cacheEntries", store.size(),
                "walFileSize", getWalFileSize(),
                "walFilePath", walWriter.getWalFilePath().toString()
        );
    }
}
