package com.epam.edgefabric.common.model;

import lombok.Builder;
import lombok.Getter;

@Getter
@Builder(toBuilder = true)
public class StoredValue {

    private final byte[] data;
    private final String contentType;
    @Builder.Default
    private final long version = 0;
    @Builder.Default
    private final Long ttl = null;

    public boolean isOlderThan(StoredValue other) {
        return this.version < other.version;
    }
}

