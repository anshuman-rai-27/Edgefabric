package com.epam.edgefabric.cache_node_service.service.write;

import com.epam.edgefabric.cache_node_service.dto.LoadBalancerRequest;
import com.epam.edgefabric.cache_node_service.dto.WriteDecision;
import com.epam.edgefabric.cache_node_service.model.CacheEntry;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;

public class DefaultCacheWritePolicy implements CacheWritePolicy {

    @Override
    public WriteDecision evaluate(Optional<CacheEntry> existing, LoadBalancerRequest incoming) {
        Objects.requireNonNull(incoming, "LoadBalancerRequest must not be null");

        long incomingVersion = incoming.getVersion();

        if (!existing.isPresent()) {
            return WriteDecision.created();
        }

        CacheEntry existingEntry = existing.get();
        long existingVersion = existingEntry.getVersion();

        if (incomingVersion < existingVersion) {
            return WriteDecision.idempotent(
                    "Stale version: incoming=" + incomingVersion + " < existing=" + existingVersion);
        }

        if (incomingVersion == existingVersion
                && Arrays.equals(existingEntry.getValue(), incoming.getData())
                && Objects.equals(existingEntry.getContentType(), incoming.getContentType())) {
            return WriteDecision.idempotent("Same version and content");
        }

        if (incomingVersion == existingVersion) {
            return WriteDecision.conflict(
                    "Same version but different content: version=" + incomingVersion);
        }

        return WriteDecision.updated();
    }
}

