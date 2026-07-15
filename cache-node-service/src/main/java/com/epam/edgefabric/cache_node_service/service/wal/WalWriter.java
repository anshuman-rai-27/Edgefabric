package com.epam.edgefabric.cache_node_service.service.wal;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import lombok.Getter;

@Getter
public class WalWriter {

    private static final Logger logger = Logger.getLogger(WalWriter.class.getName());
    private static final String LINE_SEPARATOR = System.lineSeparator();

    private final Path walFilePath;
    private final boolean syncOnEveryWrite;
    private final AtomicLong sequenceCounter;
    private FileChannel fileChannel;

    public WalWriter(String walFilePath, boolean syncOnEveryWrite) {
        this.walFilePath = Path.of(walFilePath);
        this.syncOnEveryWrite = syncOnEveryWrite;
        this.sequenceCounter = new AtomicLong(0);
    }

    public void open() throws IOException {
        try {
            Files.createDirectories(walFilePath.getParent());
            this.fileChannel = FileChannel.open(
                    walFilePath,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND,
                    StandardOpenOption.WRITE
            );
            if (logger.isLoggable(Level.INFO)) {
                boolean exists = Files.exists(walFilePath);
                boolean writable = Files.isWritable(walFilePath);
                logger.info(String.format("[WAL WRITER] WAL file opened: %s, exists: %b, writable: %b", walFilePath, exists, writable));
            }
        } catch (IOException e) {
            if (logger.isLoggable(Level.SEVERE)) {
                logger.log(Level.SEVERE, String.format("[WAL WRITER] Failed to open WAL file: %s, error: %s", walFilePath, e.getMessage()), e);
            }
            throw e;
        }
    }

    public synchronized void append(WalEntry entry) throws IOException {
        if (fileChannel == null || !fileChannel.isOpen()) {
            if (logger.isLoggable(Level.SEVERE)) {
                logger.severe(String.format("[WAL WRITER] Attempted to append but WAL writer is not open. Path: %s", walFilePath));
            }
            throw new IllegalStateException("WAL writer is not open");
        }
        try {
            String line = entry.serialize() + LINE_SEPARATOR;
            ByteBuffer buffer = ByteBuffer.wrap(line.getBytes(StandardCharsets.UTF_8));
            int bytesWritten = fileChannel.write(buffer);
            if (logger.isLoggable(Level.WARNING) && bytesWritten < buffer.limit()) {
                logger.warning(String.format("[WAL WRITER] Not all bytes written to WAL file: %s (written: %d, expected: %d)", walFilePath, bytesWritten, buffer.limit()));
            }
            if (syncOnEveryWrite) {
                fileChannel.force(true);
            }
            if (logger.isLoggable(Level.FINE)) {
                logger.fine(String.format("WAL entry appended: seq=%d, op=%s, key=%s", entry.getSequenceNumber(), entry.getOperationType(), entry.getKey()));
            }
        } catch (IOException e) {
            if (logger.isLoggable(Level.SEVERE)) {
                logger.log(Level.SEVERE, String.format("[WAL WRITER] Failed to append entry to WAL file: %s, error: %s", walFilePath, e.getMessage()), e);
            }
            throw e;
        }
    }

    public long nextSequenceNumber() {
        return sequenceCounter.incrementAndGet();
    }

    public void initializeSequence(long lastSequenceNumber) {
        sequenceCounter.set(lastSequenceNumber);
    }

    public long getFileSize() throws IOException {
        return Files.size(walFilePath);
    }


    public void close() {
        try {
            if (fileChannel != null && fileChannel.isOpen()) {
                fileChannel.force(true);
                fileChannel.close();
                logger.info("WAL writer closed");
            }
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Error closing WAL writer", e);
        }
    }
}