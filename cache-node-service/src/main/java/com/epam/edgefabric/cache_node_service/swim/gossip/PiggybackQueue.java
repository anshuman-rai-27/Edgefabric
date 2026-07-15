package com.epam.edgefabric.cache_node_service.swim.gossip;

import com.epam.edgefabric.cache_node_service.swim.model.MemberUpdate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class PiggybackQueue {

    private static final Logger log = LoggerFactory.getLogger(PiggybackQueue.class);

    private static class PiggybackEntry {
        final MemberUpdate update;
        int transmitCount;
        final long addedAt;

        PiggybackEntry(MemberUpdate update) {
            this.update = update;
            this.transmitCount = 0;
            this.addedAt = System.currentTimeMillis();
        }
    }

    private final ConcurrentHashMap<String, PiggybackEntry> entries = new ConcurrentHashMap<>();

    public void enqueue(MemberUpdate update) {
        if (update == null || update.getNodeId() == null) {
            return;
        }

        entries.compute(update.getNodeId(), (nodeId, existing) -> {
            if (existing != null && log.isTraceEnabled()) {
                log.trace("Replacing piggyback entry for {}: {} → {}",
                        nodeId, existing.update.getState(), update.getState());
            }
            return new PiggybackEntry(update);
        });

        if (log.isTraceEnabled()) {
            log.trace("Enqueued piggyback: {} {} inc:{}",
                    update.getNodeId(), update.getState(), update.getIncarnation());
        }
    }

    public List<MemberUpdate> getUpdatesForMessage(int maxItems, int clusterSize) {
        if (entries.isEmpty()) {
            return Collections.emptyList();
        }

        int maxTransmits = calculateMaxTransmits(clusterSize);

        List<PiggybackEntry> sorted;
        synchronized (this) {
            sorted = new ArrayList<>(entries.values());
        }
        sorted.sort(Comparator.comparingInt(e -> e.transmitCount));

        List<MemberUpdate> result = new ArrayList<>();
        List<PiggybackEntry> selected = sorted.subList(0, Math.min(maxItems, sorted.size()));

        for (PiggybackEntry entry : selected) {
            result.add(entry.update);
            entry.transmitCount++;
        }

        entries.entrySet().removeIf(e -> {
            if (e.getValue().transmitCount >= maxTransmits) {
                if (log.isTraceEnabled()) {
                    log.trace("Piggyback entry expired (transmitted {}x): {} {}",
                            e.getValue().transmitCount,
                            e.getKey(), e.getValue().update.getState());
                }
                return true;
            }
            return false;
        });

        return result;
    }

    public void remove(String nodeId) {
        entries.remove(nodeId);
    }

    public void clear() {
        entries.clear();
    }

    public int size() {
        return entries.size();
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    static int calculateMaxTransmits(int clusterSize) {
        int retransmitMultiplier = 3;
        if (clusterSize <= 1) {
            return retransmitMultiplier;
        }
        int logN = (int) Math.ceil(Math.log((double) clusterSize + 1) / Math.log(2));
        return retransmitMultiplier * logN;
    }

    public static int maxEntriesPerMessage(int clusterSize) {
        if (clusterSize <= 1) return 4;
        int logN = (int) Math.ceil(Math.log((double) clusterSize + 1) / Math.log(2));
        return Math.clamp((long) logN * 2, 4, 10);
    }
}