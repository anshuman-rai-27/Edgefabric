package com.epam.edgefabric.cache_node_service.config;

import com.epam.edgefabric.cache_node_service.service.wal.WalCompactor;
import com.epam.edgefabric.cache_node_service.service.wal.WalManager;
import com.epam.edgefabric.cache_node_service.service.wal.WalReader;
import com.epam.edgefabric.cache_node_service.service.wal.WalWriter;
import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.util.concurrent.ConcurrentMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Configuration class for Write-Ahead Logging (WAL) system.
 * Initializes all WAL components required for cache durability.
 */
@Configuration
public class WalConfig {

    private static final Logger logger = Logger.getLogger(WalConfig.class.getName());

    /**
     * Custom exception for WAL initialization failures.
     */
    public static class WalInitializationException extends RuntimeException {
        public WalInitializationException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Creates a WalWriter bean.
     * The WAL file path and sync policy are configured via application properties.
     *
     * @param walFilePath the path where the WAL file will be stored
     * @param syncOnEveryWrite whether to force synchronization on every write
     * @return configured WalWriter instance
     */
    @Bean
    public WalWriter walWriter(
            @Value("${wal.file.path:./data/cache.wal}") String walFilePath,
            @Value("${wal.sync.on.every.write:true}") boolean syncOnEveryWrite) {
        if (logger.isLoggable(Level.INFO)) {
            logger.info(String.format("[WAL CONFIG] Creating WalWriter bean with path: '%s', syncOnEveryWrite: %b", walFilePath, syncOnEveryWrite));
        }
        return new WalWriter(walFilePath, syncOnEveryWrite);
    }

    /**
     * Creates a WalReader bean.
     *
     * @param walFilePath the path of the WAL file to read
     * @return configured WalReader instance
     */
    @Bean
    public WalReader walReader(
            @Value("${wal.file.path:./data/cache.wal}") String walFilePath) {
        if (logger.isLoggable(Level.INFO)) {
            logger.info(String.format("Creating WalReader: path=%s", walFilePath));
        }
        return new WalReader(walFilePath);
    }

    /**
     * Creates a WalCompactor bean.
     * Compaction reduces WAL file size by removing duplicate entries.
     *
     * @param walReader the WAL reader to use for compaction
     * @param walWriter the WAL writer to use for compaction
     * @param compactionThresholdMb the file size threshold (in MB) before compaction is triggered
     * @return configured WalCompactor instance
     */
    @Bean
    public WalCompactor walCompactor(
            WalReader walReader,
            WalWriter walWriter,
            @Value("${wal.compaction.threshold.mb:100}") long compactionThresholdMb) {
        if (logger.isLoggable(Level.INFO)) {
            logger.info(String.format("Creating WalCompactor: threshold=%d MB", compactionThresholdMb));
        }
        return new WalCompactor(walReader, walWriter, compactionThresholdMb);
    }

    /**
     * Creates and initializes the WalManager bean.
     * WalManager orchestrates all WAL operations and cache recovery.
     * Initialization is performed when the bean is created.
     *
     * @param walWriter the WAL writer
     * @param walReader the WAL reader
     * @param walCompactor the WAL compactor
     * @param store the cache store to recover into
     * @return initialized WalManager instance
     */
    @Bean
    public WalManager walManager(
            WalWriter walWriter,
            WalReader walReader,
            WalCompactor walCompactor,
            ConcurrentMap<String, CacheEntry> store) {
        logger.info("Creating and initializing WalManager");

        WalManager walManager = new WalManager(walWriter, walReader, walCompactor, store);

        try {
            walManager.initialize();
            if (logger.isLoggable(Level.INFO)) {
                logger.info(String.format("WalManager initialized successfully. Cache entries: %d", walManager.getCacheEntryCount()));
            }
        } catch (IOException e) {
            throw new WalInitializationException("WAL initialization failed for file '" + walWriter.getWalFilePath() + "': " + e, e);
        }

        return walManager;
    }
}
