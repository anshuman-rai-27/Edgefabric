package com.epam.edgefabric.cache_node_service.service.wal;

import java.util.Base64;
import java.util.zip.CRC32;
import lombok.Getter;

/**
 * Represents a single entry in the Write-Ahead Log (WAL) for cache operations.
 * Immutable and serializable for persistence and recovery.
 */
@Getter
public final class WalEntry {

    private static final String DELIMITER = "|";
    private static final String NULL_MARKER = "NULL";

    private final long sequenceNumber;
    private final long timestamp;
    private final WalOperationType operationType;
    private final String key;
    private final byte[] value;
    private final String contentType;
    private final long version;
    private final Long customTTL;
    private final long checksum;

    private WalEntry(Builder builder) {
        this.sequenceNumber = builder.sequenceNumber;
        this.timestamp = builder.timestamp;
        this.operationType = builder.operationType;
        this.key = builder.key;
        this.value = builder.value;
        this.contentType = builder.contentType;
        this.version = builder.version;
        this.customTTL = builder.customTTL;
        this.checksum = builder.checksum != null ? builder.checksum : computeChecksum();
    }

    /**
     * Builder for WalEntry. Use to construct immutable WalEntry instances.
     */
    public static class Builder {
        private long sequenceNumber;
        private long timestamp;
        private WalOperationType operationType;
        private String key;
        private byte[] value;
        private String contentType;
        private long version;
        private Long customTTL;
        private Long checksum;

        public Builder sequenceNumber(long sequenceNumber) {
            this.sequenceNumber = sequenceNumber;
            return this;
        }

        public Builder timestamp(long timestamp) {
            this.timestamp = timestamp;
            return this;
        }

        public Builder operationType(WalOperationType operationType) {
            this.operationType = operationType;
            return this;
        }

        public Builder key(String key) {
            this.key = key;
            return this;
        }

        public Builder value(byte[] value) {
            this.value = value;
            return this;
        }

        public Builder contentType(String contentType) {
            this.contentType = contentType;
            return this;
        }

        public Builder version(long version) {
            this.version = version;
            return this;
        }

        public Builder customTTL(Long customTTL) {
            this.customTTL = customTTL;
            return this;
        }

        public Builder checksum(Long checksum) {
            this.checksum = checksum;
            return this;
        }

        public WalEntry build() {
            return new WalEntry(this);
        }
    }

    /**
     * Serializes this WalEntry to a string for persistence.
     * @return serialized string
     */
    public String serialize() {
        // Sonar: Use direct string concatenation for small number of fields
        return sequenceNumber + DELIMITER +
                timestamp + DELIMITER +
                operationType.name() + DELIMITER +
                key + DELIMITER +
                encodeValue() + DELIMITER +
                (contentType != null ? contentType : NULL_MARKER) + DELIMITER +
                version + DELIMITER +
                (customTTL != null ? customTTL : NULL_MARKER) + DELIMITER +
                checksum;
    }

    /**
     * Deserializes a WalEntry from a string.
     * @param line the serialized string
     * @return WalEntry instance
     * @throws IllegalArgumentException if the format is invalid
     */
    public static WalEntry deserialize(String line) {
        String[] parts = line.split("\\|", -1);

        if (parts.length != 9) {
            throw new IllegalArgumentException("Invalid WAL entry format: expected 9 fields, got " + parts.length);
        }

        long sequenceNumber = Long.parseLong(parts[0]);
        long timestamp = Long.parseLong(parts[1]);
        WalOperationType operationType = WalOperationType.valueOf(parts[2]);
        String key = parts[3];
        byte[] value = decodeValue(parts[4]);
        String contentType = NULL_MARKER.equals(parts[5]) ? null : parts[5];
        long version = Long.parseLong(parts[6]);
        Long customTTL = NULL_MARKER.equals(parts[7]) ? null : Long.parseLong(parts[7]);
        long checksum = Long.parseLong(parts[8]);

        return new WalEntry.Builder()
                .sequenceNumber(sequenceNumber)
                .timestamp(timestamp)
                .operationType(operationType)
                .key(key)
                .value(value)
                .contentType(contentType)
                .version(version)
                .customTTL(customTTL)
                .checksum(checksum)
                .build();
    }

    /**
     * Computes a CRC32 checksum for this entry.
     * @return checksum value
     */
    private long computeChecksum() {
        CRC32 crc = new CRC32();
        crc.update(Long.toString(sequenceNumber).getBytes());
        crc.update(Long.toString(timestamp).getBytes());
        crc.update(operationType.name().getBytes());
        crc.update(key.getBytes());
        if (value != null) {
            crc.update(value);
        }
        if (contentType != null) {
            crc.update(contentType.getBytes());
        }
        crc.update(Long.toString(version).getBytes());
        if (customTTL != null) {
            crc.update(Long.toString(customTTL).getBytes());
        }
        return crc.getValue();
    }

    /**
     * Validates the checksum of this entry.
     * @return true if valid, false otherwise
     */
    public boolean isValid() {
        return this.checksum == computeChecksum();
    }

    private String encodeValue() {
        if (value == null) {
            return NULL_MARKER;
        }
        return Base64.getEncoder().encodeToString(value);
    }

    private static byte[] decodeValue(String encoded) {
        if (NULL_MARKER.equals(encoded)) {
            return new byte[]{};
        }
        return Base64.getDecoder().decode(encoded);
    }


    @Override
    public String toString() {
        return "WalEntry{" +
                "sequenceNumber=" + sequenceNumber +
                ", timestamp=" + timestamp +
                ", operationType=" + operationType +
                ", key='" + key + '\'' +
                ", value(length)=" + (value != null ? value.length : 0) +
                ", contentType='" + contentType + '\'' +
                ", version=" + version +
                ", customTTL=" + customTTL +
                ", checksum=" + checksum +
                '}';
    }
}