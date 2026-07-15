package com.epam.edgefabric.cache_node_service.model;


import com.epam.edgefabric.cache_node_service.exception.KeyValueException;
import com.epam.edgefabric.cache_node_service.util.TimeProvider;
import lombok.*;


@Getter
public class CacheEntry {

    public static final long DEFAULT_TTL = 60_000;

    private final String key;
    private final byte[] value;
    private final long version;
    private final long createdAt;
    private final long ttl;
    private final long expiresAt;
    private final String contentType;

    private CacheEntry(Builder builder) {
        this.key = builder.key;
        this.value = builder.value;
        this.version = builder.version;
        this.contentType = builder.contentType;

        this.createdAt = builder.timeProvider.now();
        this.ttl = builder.ttl == null ? DEFAULT_TTL : builder.ttl;
        this.expiresAt = this.createdAt + this.ttl;
    }

    public static class Builder {
        private String key;
        private byte[] value;
        private long version = 1L;
        private Long ttl;
        private String contentType;
        private TimeProvider timeProvider;

        public Builder key(String key) {
            if(key==null){
                throw new KeyValueException("Key cannot be null");
            }
            this.key = key;
            return this;
        }

        public Builder value(byte[] value) {
            if (value == null) {
                throw new KeyValueException("Value cannot be null");
            }
            this.value = value;
            return this;
        }

        public Builder version(long version) {
            this.version = version;
            return this;
        }

        public Builder ttl(Long ttl) {
            this.ttl = ttl;
            return this;
        }

        public Builder contentType(String contentType) {
            this.contentType = contentType;
            return this;
        }

        public Builder timeProvider(TimeProvider timeProvider) {
            this.timeProvider = timeProvider;
            return this;
        }

        public CacheEntry build() {
            if (timeProvider == null) {
                throw new IllegalStateException("TimeProvider is required");
            }
            return new CacheEntry(this);
        }
    }


    public boolean isExpired(TimeProvider timeProvider) {
        return timeProvider.now() > this.createdAt + this.ttl;
    }

    public long estimatedSize() {
        long size = 0;
        size += 80;
        size += 16 + value.length;

        if (key != null) {
            size += 40 + (long) key.length() * 2;
        }

        if (contentType != null) {
            size += 40 + (long) contentType.length() * 2;
        }

        return size;
    }
}
