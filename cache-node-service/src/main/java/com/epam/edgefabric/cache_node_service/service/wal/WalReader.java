package com.epam.edgefabric.cache_node_service.service.wal;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

public class WalReader {

    private static final Logger logger = Logger.getLogger(WalReader.class.getName());

    private final Path walFilePath;

    public WalReader(String walFilePath) {
        this.walFilePath = Path.of(walFilePath);
    }

    public List<WalEntry> readAll() throws IOException {
        List<WalEntry> entries = new ArrayList<>();

        if (!Files.exists(walFilePath)) {
            logFileNotFound();
            return entries;
        }

        ReadStats stats = new ReadStats(); // Use a helper class to store stats

        try (BufferedReader reader = Files.newBufferedReader(walFilePath, StandardCharsets.UTF_8)) {
            processLines(reader, entries, stats); // Extracted to a separate method
        }

        logStats(stats); // Log stats in a separate method
        return entries;
    }

    // Logs when no WAL file is found
    private void logFileNotFound() {
        if (logger.isLoggable(Level.INFO)) {
            logger.log(Level.INFO, "No WAL file found at {0}. Nothing to read.", walFilePath);
        }
    }

    // Processes lines in the WAL file
    private void processLines(BufferedReader reader, List<WalEntry> entries, ReadStats stats) throws IOException {
        String line;
        while ((line = reader.readLine()) != null) {
            stats.totalLines++;

            if (line.trim().isEmpty()) {
                stats.emptyLines++;
                continue;
            }

            processLine(line, entries, stats);
        }
    }

    // Processes a single line from the file
    private void processLine(String line, List<WalEntry> entries, ReadStats stats) {
        try {
            WalEntry entry = WalEntry.deserialize(line);

            if (entry.isValid()) {
                entries.add(entry);
                stats.validEntries++;
            } else {
                stats.corruptedEntries++;
                logCorruptedEntry(stats.totalLines);
            }
        } catch (Exception e) {
            stats.corruptedEntries++;
            logParseException(stats.totalLines, e);
        }
    }

    // Logs when an entry is corrupted
    private void logCorruptedEntry(long lineNumber) {
        if (logger.isLoggable(Level.WARNING)) {
            logger.log(Level.WARNING, "Corrupted WAL entry at line {0}: checksum mismatch. Skipping.", lineNumber);
        }
    }

    // Logs when a line fails to parse
    private void logParseException(long lineNumber, Exception e) {
        if (logger.isLoggable(Level.WARNING)) {
            logger.log(Level.WARNING,
                    String.format("Failed to parse WAL entry at line %d. Skipping. Reason: %s",
                            lineNumber, e.getMessage()), e);
        }
    }

    // Logs the final read statistics
    private void logStats(ReadStats stats) {
        if (logger.isLoggable(Level.INFO)) {
            logger.log(Level.INFO,
                    String.format("WAL read complete: totalLines=%d, validEntries=%d, corruptedEntries=%d, emptyLines=%d",
                            stats.totalLines, stats.validEntries, stats.corruptedEntries, stats.emptyLines));
        }
    }

    // Helper class to track stats
    private static class ReadStats {
        long totalLines = 0;
        long validEntries = 0;
        long corruptedEntries = 0;
        long emptyLines = 0;
    }
    public long findLastSequenceNumber() throws IOException {
        List<WalEntry> entries = readAll();

        if (entries.isEmpty()) {
            return 0;
        }

        return entries.stream()
                .mapToLong(WalEntry::getSequenceNumber)
                .max()
                .orElse(0);
    }

    public boolean walFileExists() {
        return Files.exists(walFilePath);
    }
}