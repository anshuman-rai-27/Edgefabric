package com.epam.edgefabric.loadbalancer.ratelimit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitStoreTest {

    private RateLimitStore store;

    @BeforeEach
    void setUp() {
        store = new RateLimitStore();
    }

    @Test
    @DisplayName("Should create read counter on first access")
    void shouldCreateReadCounterOnFirstAccess() {
        SlidingWindowCounter counter = store.getReadCounter("client-1");
        assertThat(counter).isNotNull();
        assertThat(counter.getCurrentCount()).isZero();
    }

    @Test
    @DisplayName("Should return same read counter for same clientId")
    void shouldReturnSameReadCounterForSameClient() {
        SlidingWindowCounter first = store.getReadCounter("client-1");
        first.increment();
        SlidingWindowCounter second = store.getReadCounter("client-1");
        assertThat(second.getCurrentCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("Should create write counter on first access")
    void shouldCreateWriteCounterOnFirstAccess() {
        SlidingWindowCounter counter = store.getWriteCounter("client-1");
        assertThat(counter).isNotNull();
        assertThat(counter.getCurrentCount()).isZero();
    }

    @Test
    @DisplayName("Should isolate read and write counters")
    void shouldIsolateReadAndWriteCounters() {
        store.getReadCounter("client-1").increment();
        store.getReadCounter("client-1").increment();
        store.getWriteCounter("client-1").increment();

        assertThat(store.getReadCounter("client-1").getCurrentCount()).isEqualTo(2);
        assertThat(store.getWriteCounter("client-1").getCurrentCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("Should store and retrieve peer state")
    void shouldStoreAndRetrievePeerState() {
        Map<String, RateLimitSyncPayload.ClientCounters> perClient = new HashMap<>();
        perClient.put("client-1", RateLimitSyncPayload.ClientCounters.builder()
                .readCurrCount(10).readPrevCount(5)
                .writeCurrCount(3).writePrevCount(2)
                .build());

        RateLimitStore.PeerState state = new RateLimitStore.PeerState(
                System.currentTimeMillis(), perClient, 100, 50, 1000L, 2000L);
        store.updatePeerState("lb-2", state);

        assertThat(store.getPeerStates()).containsKey("lb-2");
        assertThat(store.getPeerStates().get("lb-2").getGlobalCurrCount()).isEqualTo(50);
        assertThat(store.getPeerStates().get("lb-2").getPerClient().get("client-1").getReadCurrCount()).isEqualTo(10);
    }

    @Test
    @DisplayName("Should overwrite peer state on update")
    void shouldOverwritePeerStateOnUpdate() {
        RateLimitStore.PeerState state1 = new RateLimitStore.PeerState(
                1000L, Map.of(), 10, 5, 1000L, 2000L);
        RateLimitStore.PeerState state2 = new RateLimitStore.PeerState(
                2000L, Map.of(), 20, 15, 1000L, 2000L);

        store.updatePeerState("lb-2", state1);
        store.updatePeerState("lb-2", state2);

        assertThat(store.getPeerStates().get("lb-2").getGlobalPrevCount()).isEqualTo(20);
    }

    @Test
    @DisplayName("Should remove stale peers")
    void shouldRemoveStalePeers() {
        RateLimitStore.PeerState freshState = new RateLimitStore.PeerState(
                System.currentTimeMillis(), Map.of(), 0, 0, 1000L, 2000L);
        RateLimitStore.PeerState staleState = new RateLimitStore.PeerState(
                System.currentTimeMillis() - 20_000L, Map.of(), 0, 0, 1000L, 2000L);

        store.updatePeerState("lb-fresh", freshState);
        store.updatePeerState("lb-stale", staleState);

        store.removeStalePeers(10_000L);

        assertThat(store.getPeerStates()).containsKey("lb-fresh");
        assertThat(store.getPeerStates()).doesNotContainKey("lb-stale");
    }

    @Test
    @DisplayName("Should provide global counter")
    void shouldProvideGlobalCounter() {
        SlidingWindowCounter global = store.getGlobalCounter();
        assertThat(global).isNotNull();
        global.increment();
        global.increment();
        assertThat(global.getCurrentCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("Should track multiple clients independently")
    void shouldTrackMultipleClientsIndependently() {
        store.getWriteCounter("alpha").increment();
        store.getWriteCounter("alpha").increment();
        store.getWriteCounter("beta").increment();

        assertThat(store.getWriteCounters()).containsKey("alpha");
        assertThat(store.getWriteCounters()).containsKey("beta");
        assertThat(store.getWriteCounter("alpha").getCurrentCount()).isEqualTo(2);
        assertThat(store.getWriteCounter("beta").getCurrentCount()).isEqualTo(1);
    }
}

