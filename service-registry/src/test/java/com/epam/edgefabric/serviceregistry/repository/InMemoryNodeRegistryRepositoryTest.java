package com.epam.edgefabric.serviceregistry.repository;

import com.epam.edgefabric.serviceregistry.model.cachenodemodel.CacheNodeRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class InMemoryNodeRegistryRepositoryTest {

    private InMemoryNodeRegistryRepository repository;

    private static CacheNodeRecord createRecord(String nodeId) {
        return CacheNodeRecord.builder()
                .nodeId(nodeId)
                .host("10.0.0.1")
                .port(8080)
                .incarnation(1)
                .build();
    }

    @BeforeEach
    void setUp() {
        repository = new InMemoryNodeRegistryRepository();
    }

    // containsKey — returns false for absent key
    @Test
    void containsKeyReturnsFalseWhenAbsent() {
        assertThat(repository.containsKey("missing")).isFalse();
    }

    // put + containsKey — returns true after put
    @Test
    void putMakesKeyPresent() {
        repository.put("node-1", createRecord("node-1"));
        assertThat(repository.containsKey("node-1")).isTrue();
    }

    // get — returns the record that was put
    @Test
    void getReturnsPutcreateRecord() {
        CacheNodeRecord r = createRecord("node-2");
        repository.put("node-2", r);
        assertThat(repository.get("node-2")).isSameAs(r);
    }

    // get — returns null for absent key
    @Test
    void getReturnsNullForAbsentKey() {
        assertThat(repository.get("absent")).isNull();
    }

    // putIfAbsent — returns null (no previous) and stores the record on first call
    @Test
    void putIfAbsentInsertsAndReturnsNullWhenAbsent() {
        CacheNodeRecord r = createRecord("node-3");
        CacheNodeRecord previous = repository.putIfAbsent("node-3", r);

        assertThat(previous).isNull();
        assertThat(repository.get("node-3")).isSameAs(r);
    }

    // putIfAbsent — returns existing record without overwriting when key is already present
    @Test
    void putIfAbsentReturnsExistingRecordWithoutOverwriting() {
        CacheNodeRecord first = createRecord("node-4");
        CacheNodeRecord second = CacheNodeRecord.builder()
                .nodeId("node-4").host("10.0.0.9").port(9090).incarnation(2).build();

        repository.put("node-4", first);
        CacheNodeRecord returned = repository.putIfAbsent("node-4", second);

        assertThat(returned).isSameAs(first);
        assertThat(repository.get("node-4")).isSameAs(first); // not overwritten
    }

    // remove(key) — returns removed record and key is no longer present
    @Test
    void removeReturnsRemovedcreateRecord() {
        CacheNodeRecord r = createRecord("node-5");
        repository.put("node-5", r);

        CacheNodeRecord removed = repository.remove("node-5");

        assertThat(removed).isSameAs(r);
        assertThat(repository.containsKey("node-5")).isFalse();
    }

    // remove(key) — returns null when key is absent
    @Test
    void removeReturnsNullForAbsentKey() {
        assertThat(repository.remove("ghost")).isNull();
    }

    // CAS remove(key, record) — returns true and removes when record matches
    @Test
    void casRemoveReturnsTrueAndRemovesWhenRecordMatches() {
        CacheNodeRecord r = createRecord("node-6");
        repository.put("node-6", r);

        boolean removed = repository.remove("node-6", r);

        assertThat(removed).isTrue();
        assertThat(repository.containsKey("node-6")).isFalse();
    }

    // CAS remove(key, record) — returns false and keeps entry when record does not match
    @Test
    void casRemoveReturnsFalseWhenRecordDoesNotMatch() {
        CacheNodeRecord stored = createRecord("node-7");
        CacheNodeRecord different = CacheNodeRecord.builder()
                .nodeId("node-7").host("other").port(9999).incarnation(99).build();
        repository.put("node-7", stored);

        boolean removed = repository.remove("node-7", different);

        assertThat(removed).isFalse();
        assertThat(repository.containsKey("node-7")).isTrue();
    }

    // CAS remove — returns false when key is absent
    @Test
    void casRemoveReturnsFalseForAbsentKey() {
        boolean removed = repository.remove("absent", createRecord("absent"));
        assertThat(removed).isFalse();
    }

    // values — returns all stored records
    @Test
    void valuesReturnAllStoredRecords() {
        repository.put("n1", createRecord("n1"));
        repository.put("n2", createRecord("n2"));
        repository.put("n3", createRecord("n3"));

        Collection<CacheNodeRecord> values = repository.values();

        assertThat(values).hasSize(3);
    }

    // values — returns empty collection when store is empty
    @Test
    void valuesReturnEmptyCollectionWhenEmpty() {
        assertThat(repository.values()).isEmpty();
    }

    // put overwrite — replaces existing record
    @Test
    void putOverwritesExistingcreateRecord() {
        CacheNodeRecord v1 = createRecord("node-8");
        CacheNodeRecord v2 = CacheNodeRecord.builder()
                .nodeId("node-8").host("10.0.0.2").port(8082).incarnation(2).build();

        repository.put("node-8", v1);
        repository.put("node-8", v2);

        assertThat(repository.get("node-8")).isSameAs(v2);
    }

    // CAS remove — concurrent deregistration: exactly one thread removes, no double-fire
    @Test
    void casRemoveConcurrentCallsShouldAllowOnlyOneSuccessfulRemoval() throws InterruptedException {
        CacheNodeRecord r = createRecord("shared-node");
        repository.put("shared-node", r);

        int threads = 10;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger successCount = new AtomicInteger(0);
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        go.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    if (repository.remove("shared-node", r)) {
                        successCount.incrementAndGet();
                    }
                });
            }

            ready.await();
            go.countDown();
        }

        // Only one thread should have succeeded in removing the record
        assertThat(successCount.get()).isEqualTo(1);
        assertThat(repository.containsKey("shared-node")).isFalse();
    }
}
