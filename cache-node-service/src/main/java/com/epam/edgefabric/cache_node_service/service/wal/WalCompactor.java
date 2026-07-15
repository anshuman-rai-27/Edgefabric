package com.epam.edgefabric.cache_node_service.service.wal;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

public class WalCompactor {

    private static final Logger logger = Logger.getLogger(WalCompactor.class.getName());
    private static final String LINE_SEPARATOR = System.lineSeparator();
    private static final String TEMP_FILE_SUFFIX = ".compacting";

    private final WalReader walReader;
    private final WalWriter walWriter;
    private final long compactionThresholdBytes;

    public WalCompactor(WalReader walReader, WalWriter walWriter, long compactionThresholdMb) {
        this.walReader = walReader;
        this.walWriter = walWriter;
        this.compactionThresholdBytes = compactionThresholdMb * 1024 * 1024;
    }

    public boolean isCompactionNeeded() {
        try {
            long currentSize = walWriter.getFileSize();
            boolean needed = currentSize >= compactionThresholdBytes;

            if (needed && logger.isLoggable(Level.INFO)) {
                logger.info(String.format(
                        "Compaction needed: fileSize=%dKB, threshold=%dKB",
                        (currentSize / 1024), (compactionThresholdBytes / 1024)
                ));
            }

            return needed;
        } catch (IOException e) {
            logger.log(Level.WARNING, "Failed to check WAL file size", e);
            return false;
        }
    }

    public synchronized void compact() throws IOException {
        logger.info("WAL compaction started");

        // Step 1: Read all valid entries
        List<WalEntry> allEntries = walReader.readAll();

        if (allEntries.isEmpty()) {
            logger.info("WAL is empty. Nothing to compact.");
            return;
        }

        // Step 2: Keep only the latest entry per key
        Map<String, WalEntry> latestPerKey = new LinkedHashMap<>();

        for (WalEntry entry : allEntries) {
            if (entry.getOperationType() == WalOperationType.DELETE) {
                latestPerKey.remove(entry.getKey());
            } else {
                latestPerKey.put(entry.getKey(), entry);
            }
        }

        long beforeCount = allEntries.size();
        long afterCount = latestPerKey.size();

        // Step 3: Write compacted entries to temp file
        Path walFilePath = walWriter.getWalFilePath();
        Path tempFilePath = walFilePath.resolveSibling(walFilePath.getFileName() + TEMP_FILE_SUFFIX);

        try (FileChannel tempChannel = FileChannel.open(
                tempFilePath,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {

            for (WalEntry entry : latestPerKey.values()) {
                String line = entry.serialize() + LINE_SEPARATOR;
                ByteBuffer buffer = ByteBuffer.wrap(line.getBytes(StandardCharsets.UTF_8));
                tempChannel.write(buffer);
            }

            tempChannel.force(true);
        }

        // Step 4: Close current writer, replace file, reopen writer
        walWriter.close();

        Files.move(tempFilePath, walFilePath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);

        walWriter.open();

        if (logger.isLoggable(Level.INFO)) {
            logger.info(String.format(
                    "WAL compaction complete: entriesBefore=%d, entriesAfter=%d, entriesRemoved=%d",
                    beforeCount, afterCount, (beforeCount - afterCount)
            ));
        }
    }

    public void compactIfNeeded() {
        if (isCompactionNeeded()) {
            try {
                compact();
            } catch (IOException e) {
                logger.log(Level.SEVERE, "WAL compaction failed", e);
            }
        }
    }
}