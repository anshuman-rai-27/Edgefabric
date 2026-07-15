package com.epam.edgefabric.loadbalancer.rebalance.model;

import com.epam.edgefabric.common.model.CacheNode;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.UUID;

public record MigrationTask(
        String id,
        CacheNode source,
        CacheNode target,
        long rangeStart,
        long rangeEnd,
        MigrationPriority priority
) {

    public MigrationTask {
        Objects.requireNonNull(id, "Task id must not be null");
        Objects.requireNonNull(source, "Source node must not be null");
        Objects.requireNonNull(target, "Target node must not be null");
        Objects.requireNonNull(priority, "Priority must not be null");
        if (source.equals(target)) {
            throw new IllegalArgumentException("Source and target node must differ");
        }
    }

    public static MigrationTask of(CacheNode source, CacheNode target,
                                    long rangeStart, long rangeEnd,
                                    MigrationPriority priority) {
        return new MigrationTask(UUID.randomUUID().toString(), source, target,
                rangeStart, rangeEnd, priority);
    }

    @Override
    public @NotNull String toString() {
        return "MigrationTask{" +
                "id='" + id + '\'' +
                ", source=" + source.getNodeId() +
                ", target=" + target.getNodeId() +
                ", range=[" + rangeStart + ", " + rangeEnd + ")" +
                ", priority=" + priority +
                '}';
    }
}

