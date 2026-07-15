package com.epam.edgefabric.cache_node_service.service;

import com.epam.edgefabric.cache_node_service.dto.LoadBalancerRequest;
import com.epam.edgefabric.cache_node_service.enums.CacheWriteResult;
import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.service.ttl.TTLService;
import com.epam.edgefabric.cache_node_service.service.eviction.EvictionStrategy;
import com.epam.edgefabric.cache_node_service.service.event.CacheEventPublisher;
import com.epam.edgefabric.cache_node_service.service.event.WebSocketCacheEventPublisher;
import com.epam.edgefabric.cache_node_service.service.store.ConcurrentMapCacheStore;
import com.epam.edgefabric.cache_node_service.service.write.DefaultCacheWritePolicy;
import com.epam.edgefabric.cache_node_service.service.read.LazyExpiringReadPolicy;
import com.epam.edgefabric.cache_node_service.util.TimeProvider;
import com.epam.edgefabric.cache_node_service.service.wal.WalCompactor;
import com.epam.edgefabric.cache_node_service.service.wal.WalManager;
import com.epam.edgefabric.cache_node_service.service.wal.WalReader;
import com.epam.edgefabric.cache_node_service.service.wal.WalWriter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import com.epam.edgefabric.cache_node_service.service.websocket.MessageTemplate;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * Integration tests for CacheServiceImpl with WAL support.
 * Verifies that write operations are properly logged to WAL.
 */
class CacheServiceImplWalIntegrationTest {

    @TempDir
    Path tempDir;

    private CacheServiceImpl cacheService;
    private WalManager walManager;
    private ConcurrentMap<String, CacheEntry> store;
    
    @Mock
    private MessageTemplate messagingTemplate;
    @Mock
    private TTLService ttlService;
    @Mock
    private EvictionStrategy evictionStrategy;

    @BeforeEach
    void setUp() throws IOException {
        // Use try-with-resources for AutoCloseable
        try (AutoCloseable ignored = MockitoAnnotations.openMocks(this)) {
            // Setup WAL
            String walFilePath = tempDir.resolve("wal.log").toString();
            store = new ConcurrentHashMap<>();
            WalWriter walWriter = new WalWriter(walFilePath, true);
            WalReader walReader = new WalReader(walFilePath);
            WalCompactor walCompactor = new WalCompactor(walReader, walWriter, 1);
            walManager = new WalManager(walWriter, walReader, walCompactor, store);
            walManager.initialize();
            // Setup CacheService dependencies
            CacheEventPublisher eventPublisher = new WebSocketCacheEventPublisher(messagingTemplate);
            TimeProvider timeProvider = System::currentTimeMillis;
            // Setup CacheService with WAL and messaging
            cacheService = new CacheServiceImpl(
                new ConcurrentMapCacheStore(store),
                eventPublisher,
                ttlService,
                evictionStrategy,
                new DefaultCacheWritePolicy(),
                new LazyExpiringReadPolicy(),
                timeProvider,
                walManager,
                new SimpleMeterRegistry()
            );
        } catch (Exception e) {
            throw new IOException("Failed to initialize mocks", e);
        }
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        // Ensure WAL resources are closed to avoid resource leaks
        if (walManager != null) {
            walManager.shutdown();
        }
    }

    @Test
    void shouldWriteDataToWalOnCacheWrite() throws InterruptedException {
        LoadBalancerRequest request = new LoadBalancerRequest(
                "test-value".getBytes(),
                "text/plain",
                1L,
                null
        );

        cacheService.write("key1", request);

        // Verify WAL entry was created
        assertEquals(1, walManager.getWalStats().get("cacheEntries"), "WAL should contain one cache entry after write");
    }

    @Test
    void shouldWriteMultipleEntriesToWal() throws InterruptedException {
        for (int i = 0; i < 5; i++) {
            LoadBalancerRequest request = new LoadBalancerRequest(
                    ("value-" + i).getBytes(),
                    "text/plain",
                    (long) i + 1,
                    null
            );
            cacheService.write("key" + i, request);
        }

        // Verify cache contains all entries
        assertEquals(5, store.size(), "Cache should contain 5 entries after 5 writes");
    }

    @Test
    void shouldUpdateExistingKeyInWal() throws InterruptedException {
        LoadBalancerRequest request1 = new LoadBalancerRequest(
                "value1".getBytes(),
                "text/plain",
                1L,
                null
        );
        LoadBalancerRequest request2 = new LoadBalancerRequest(
                "value2".getBytes(),
                "text/plain",
                2L,
                null
        );

        CacheWriteResult result1 = cacheService.write("key1", request1);
        CacheWriteResult result2 = cacheService.write("key1", request2);

        assertEquals(CacheWriteResult.CREATED, result1, "First write should create entry");
        assertEquals(CacheWriteResult.UPDATED, result2, "Second write should update entry");
        assertEquals(1, store.size(), "Store should contain only one entry for the same key");
    }

    @Test
    void shouldRejectStaleVersion() throws InterruptedException {
        LoadBalancerRequest request1 = new LoadBalancerRequest(
                "value1".getBytes(),
                "text/plain",
                2L,
                null
        );
        LoadBalancerRequest request2 = new LoadBalancerRequest(
                "value2".getBytes(),
                "text/plain",
                1L,
                null
        );

        cacheService.write("key1", request1);
        CacheWriteResult result = cacheService.write("key1", request2);

        assertEquals(CacheWriteResult.IDEMPOTENT, result, "Stale version should be idempotent and not update cache");
    }

    @Test
    void shouldHandleWriteWithCustomTTL() throws InterruptedException {
        LoadBalancerRequest request = new LoadBalancerRequest(
                "value".getBytes(),
                "text/plain",
                1L,
                60000L
        );

        CacheWriteResult result = cacheService.write("key1", request);

        assertEquals(CacheWriteResult.CREATED, result, "Write with custom TTL should create entry");
        CacheEntry entry = store.get("key1");
        assertNotNull(entry, "Cache entry should not be null after write");
        assertEquals(60000L, entry.getTtl(), "TTL should be set to 60000L");
    }

    @Test
    void shouldNotifyTTLServiceOnWrite() throws InterruptedException {
        LoadBalancerRequest request = new LoadBalancerRequest(
                "value".getBytes(),
                "text/plain",
                1L,
                null
        );

        cacheService.write("key1", request);

        verify(ttlService, times(1)).register(anyString(), anyLong());
    }
}
