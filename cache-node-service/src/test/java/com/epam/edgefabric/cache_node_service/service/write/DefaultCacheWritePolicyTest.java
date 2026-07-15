package com.epam.edgefabric.cache_node_service.service.write;

import com.epam.edgefabric.cache_node_service.dto.LoadBalancerRequest;
import com.epam.edgefabric.cache_node_service.dto.WriteDecision;
import com.epam.edgefabric.cache_node_service.enums.CacheWriteResult;
import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@DisplayName("DefaultCacheWritePolicy")
class DefaultCacheWritePolicyTest {

    private DefaultCacheWritePolicy policy;

    @BeforeEach
    void setUp() {
        policy = new DefaultCacheWritePolicy();
    }

    @Test
    @DisplayName("Should return CREATED when no existing entry")
    void evaluate_NoExistingEntry_ShouldReturnCreated() {
        LoadBalancerRequest request = new LoadBalancerRequest("data".getBytes(), "text/plain", 1L, null);

        WriteDecision decision = policy.evaluate(Optional.empty(), request);

        assertThat(decision.getResult()).isEqualTo(CacheWriteResult.CREATED);
        assertThat(decision.shouldPersist()).isTrue();
    }

    @Test
    @DisplayName("Should return UPDATED when incoming version is newer")
    void evaluate_NewerVersion_ShouldReturnUpdated() {
        CacheEntry existing = new CacheEntry.Builder()
                .key("k")
                .value("old".getBytes())
                .contentType("text/plain")
                .version(1L)
                .ttl(1000L)
                .timeProvider(System::currentTimeMillis)
                .build();
        LoadBalancerRequest request = new LoadBalancerRequest("new".getBytes(), "text/plain", 2L, null);

        WriteDecision decision = policy.evaluate(Optional.of(existing), request);

        assertThat(decision.getResult()).isEqualTo(CacheWriteResult.UPDATED);
        assertThat(decision.shouldPersist()).isTrue();
    }

    @Test
    @DisplayName("Should return IDEMPOTENT when incoming version is stale")
    void evaluate_StaleVersion_ShouldReturnIdempotent() {
        CacheEntry existing = new CacheEntry.Builder()
                .key("k")
                .value("data".getBytes())
                .contentType("text/plain")
                .version(5L)
                .ttl(1000L)
                .timeProvider(System::currentTimeMillis)
                .build();
        LoadBalancerRequest request = new LoadBalancerRequest("data".getBytes(), "text/plain", 3L, null);

        WriteDecision decision = policy.evaluate(Optional.of(existing), request);

        assertThat(decision.getResult()).isEqualTo(CacheWriteResult.IDEMPOTENT);
        assertThat(decision.shouldPersist()).isFalse();
    }

    @Test
    @DisplayName("Should return IDEMPOTENT when same version and same payload")
    void evaluate_SameVersionSamePayload_ShouldReturnIdempotent() {
        byte[] data = "data".getBytes();
        CacheEntry existing = new CacheEntry.Builder()
                .key("k")
                .value(data)
                .contentType("text/plain")
                .version(1L)
                .ttl(1000L)
                .timeProvider(System::currentTimeMillis)
                .build();
        LoadBalancerRequest request = new LoadBalancerRequest(data, "text/plain", 1L, null);

        WriteDecision decision = policy.evaluate(Optional.of(existing), request);

        assertThat(decision.getResult()).isEqualTo(CacheWriteResult.IDEMPOTENT);
        assertThat(decision.shouldPersist()).isFalse();
    }

    @Test
    @DisplayName("Should return CONFLICT when same version but different payload")
    void evaluate_SameVersionDifferentPayload_ShouldReturnConflict() {
        CacheEntry existing = new CacheEntry.Builder()
                .key("k")
                .value("old".getBytes())
                .contentType("text/plain")
                .version(1L)
                .ttl(1000L)
                .timeProvider(System::currentTimeMillis)
                .build();
        LoadBalancerRequest request = new LoadBalancerRequest("new".getBytes(), "text/plain", 1L, null);

        WriteDecision decision = policy.evaluate(Optional.of(existing), request);

        assertThat(decision.getResult()).isEqualTo(CacheWriteResult.CONFLICT);
        assertThat(decision.shouldPersist()).isTrue();
    }

    @Test
    @DisplayName("Should throw NullPointerException for null request")
    void evaluate_NullRequest_ShouldThrow() {
        Optional<CacheEntry> empty = Optional.empty();
        assertThrows(NullPointerException.class, () -> policy.evaluate(empty, null));
    }
}

