package com.epam.edgefabric.loadbalancer.ratelimit;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory store holding per-client sliding window counters (read + write)
 * and a global ops/sec counter for this LB instance.
 */
@Slf4j
@Component
public class RateLimitStore {

    private static final long ONE_MINUTE_MS = 60_000L;
    private static final long ONE_SECOND_MS = 1_000L;

    /**
     * Per-client read counters. Key = clientId.
     */
    private final ConcurrentHashMap<String, SlidingWindowCounter> readCounters = new ConcurrentHashMap<>();

    /**
     * Per-client write counters. Key = clientId.
     */
    private final ConcurrentHashMap<String, SlidingWindowCounter> writeCounters = new ConcurrentHashMap<>();

    /**
     * Global ops/sec counter (across all clients).
     */
    @Getter
    private final SlidingWindowCounter globalCounter = new SlidingWindowCounter(ONE_SECOND_MS);

    /**
     * Peer state received via MQTT. Key = instanceId.
     */
    private final ConcurrentHashMap<String, PeerState> peerStates = new ConcurrentHashMap<>();

    public SlidingWindowCounter getReadCounter(String clientId) {
        return readCounters.computeIfAbsent(clientId, k -> new SlidingWindowCounter(ONE_MINUTE_MS));
    }

    public SlidingWindowCounter getWriteCounter(String clientId) {
        return writeCounters.computeIfAbsent(clientId, k -> new SlidingWindowCounter(ONE_MINUTE_MS));
    }

    public void updatePeerState(String instanceId, PeerState state) {
        peerStates.put(instanceId, state);
    }

    public void removeStalePeers(long staleThresholdMs) {
        long now = System.currentTimeMillis();
        peerStates.entrySet().removeIf(entry -> {
            boolean stale = (now - entry.getValue().getTimestamp()) > staleThresholdMs;
            if (stale) {
                log.warn("Removing stale peer state for instance: {}", entry.getKey());
            }
            return stale;
        });
    }

    public Map<String, PeerState> getPeerStates() {
        return peerStates;
    }

    public Map<String, SlidingWindowCounter> getReadCounters() {
        return readCounters;
    }

    public Map<String, SlidingWindowCounter> getWriteCounters() {
        return writeCounters;
    }

    /**
     * Holds rate-limit counter snapshot received from a peer LB instance.
     */
    @Getter
    public static class PeerState {
        private final long timestamp;
        private final Map<String, RateLimitSyncPayload.ClientCounters> perClient;
        private final long globalPrevCount;
        private final long globalCurrCount;
        private final long globalWindowStart;
        private final long perClientWindowStart;

        public PeerState(long timestamp,
                         Map<String, RateLimitSyncPayload.ClientCounters> perClient,
                         long globalPrevCount,
                         long globalCurrCount,
                         long globalWindowStart,
                         long perClientWindowStart) {
            this.timestamp = timestamp;
            this.perClient = perClient;
            this.globalPrevCount = globalPrevCount;
            this.globalCurrCount = globalCurrCount;
            this.globalWindowStart = globalWindowStart;
            this.perClientWindowStart = perClientWindowStart;
        }
    }
}

