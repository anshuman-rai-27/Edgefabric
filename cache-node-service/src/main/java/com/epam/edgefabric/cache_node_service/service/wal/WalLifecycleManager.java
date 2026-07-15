package com.epam.edgefabric.cache_node_service.service.wal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;

/**
 * WAL Lifecycle manager that handles graceful shutdown of the WAL system.
 * Ensures all WAL data is properly persisted when the application shuts down.
 */
@Component
public class WalLifecycleManager {

    private static final Logger logger = LoggerFactory.getLogger(WalLifecycleManager.class);

    private final WalManager walManager;

    public WalLifecycleManager(WalManager walManager) {
        this.walManager = walManager;
    }

    /**
     * Called when the application context is shutting down.
     * Gracefully closes the WAL manager to ensure all buffered data is written to disk.
     */
    @PreDestroy
    public void shutdown() {
        logger.info("WAL Lifecycle shutdown initiated");
        try {
            walManager.shutdown();
            logger.info("WAL Manager shut down successfully");
        } catch (Exception e) {
            logger.error("Error during WAL Manager shutdown", e);
        }
    }
}


