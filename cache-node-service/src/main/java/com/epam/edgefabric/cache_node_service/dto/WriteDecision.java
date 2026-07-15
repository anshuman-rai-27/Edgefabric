package com.epam.edgefabric.cache_node_service.dto;

import com.epam.edgefabric.cache_node_service.enums.CacheWriteResult;
import lombok.Getter;

import java.util.Objects;
@Getter
public class WriteDecision {

    private final CacheWriteResult result;
    private final boolean shouldPersist;
    private final String reason;

    private WriteDecision(CacheWriteResult result, boolean shouldPersist, String reason) {
        this.result = Objects.requireNonNull(result);
        this.shouldPersist = shouldPersist;
        this.reason = reason;
    }

    public static WriteDecision created() {
        return new WriteDecision(CacheWriteResult.CREATED, true, "New entry created");
    }

    public static WriteDecision updated() {
        return new WriteDecision(CacheWriteResult.UPDATED, true, "Entry updated");
    }

    public static WriteDecision conflict(String reason) {
        return new WriteDecision(CacheWriteResult.CONFLICT, true, reason);
    }

    public static WriteDecision idempotent(String reason) {
        return new WriteDecision(CacheWriteResult.IDEMPOTENT, false, reason);
    }

    public boolean shouldPersist() {
        return shouldPersist;
    }

    public String getType() {
        return result.name();
    }
    @Override
    public String toString() {
        return "WriteDecision{result=" + result + ", shouldPersist=" + shouldPersist + ", reason='" + reason + "'}";
    }

}

