package com.epam.edgefabric.cache_node_service.service.wal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * WAL Monitoring component that periodically checks WAL health and performs maintenance tasks.
 * This includes checking if compaction is needed and logging WAL statistics.
 */
@Component
public class WalMonitor {

    private static final Logger logger = LoggerFactory.getLogger(WalMonitor.class);

    private final WalManager walManager;

    public WalMonitor(WalManager walManager) {
        this.walManager = walManager;
    }

    /**
     * Helper to get compaction threshold via reflection for monitoring/logging.
     */
    private Long getCompactionThreshold() {
        try {
            java.lang.reflect.Field compactorField = walManager.getClass().getDeclaredField("walCompactor");
            // NOSONAR: Reflection required for monitoring, field is private
            compactorField.setAccessible(true); // NOSONAR
            Object compactor = compactorField.get(walManager);
            java.lang.reflect.Field thresholdField = compactor.getClass().getDeclaredField("compactionThresholdBytes");
            // NOSONAR: Reflection required for monitoring, field is private
            thresholdField.setAccessible(true); // NOSONAR
            return thresholdField.getLong(compactor);
        } catch (Exception e) {
            if (logger.isWarnEnabled()) {
                logger.warn("[WAL MONITOR] Could not determine compaction threshold via reflection: {}", e.getMessage());
            }
            return null;
        }
    }

    /**
     * Periodically checks if WAL compaction is needed and performs it.
     * Runs every 5 minutes (300000 ms).
     */
    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void checkAndCompactWal() {
        try {
            logger.info("[WAL MONITOR] Scheduled compaction check triggered");
            Map<String, Object> stats = walManager.getWalStats();
            String walFilePath = String.valueOf(stats.get("walFilePath"));
            long walFileSize = (long) stats.get("walFileSize");
            logger.info("[WAL MONITOR] WAL file path: {}", walFilePath);
            logger.info("[WAL MONITOR] WAL file size: {} bytes ({} KB)", walFileSize, walFileSize / 1024);
            Long threshold = getCompactionThreshold();
            if (threshold != null) {
                logger.info("[WAL MONITOR] WAL compaction threshold: {} bytes ({} KB)", threshold, threshold / 1024);
            }
            logger.info("[WAL MONITOR] Invoking compaction check...");
            walManager.compactIfNeeded();
            logger.info("[WAL MONITOR] Compaction check completed");
        } catch (Exception e) {
            if (logger.isErrorEnabled()) {
                logger.error("Error during WAL compaction check", e);
            }
        }
    }

    /**
     * Periodically logs WAL statistics for monitoring purposes.
     * Runs every 10 minutes (600000 ms).
     */
    @Scheduled(fixedDelay = 600000, initialDelay = 120000)
    public void logWalStats() {
        try {
            Map<String, Object> stats = walManager.getWalStats();
            logger.info("WAL Statistics: {}", stats);
        } catch (Exception e) {
            logger.error("Error retrieving WAL statistics", e);
        }
    }
}
