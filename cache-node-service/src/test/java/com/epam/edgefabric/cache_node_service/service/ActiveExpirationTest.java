package com.epam.edgefabric.cache_node_service.service;

import com.epam.edgefabric.cache_node_service.TestConfig;
import com.epam.edgefabric.cache_node_service.dto.LoadBalancerRequest;
import com.epam.edgefabric.cache_node_service.enums.CacheWriteResult;
import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.service.eviction.EvictionStrategy;
import com.epam.edgefabric.cache_node_service.service.event.CacheEventPublisher;
import com.epam.edgefabric.cache_node_service.service.read.LazyExpiringReadPolicy;
import com.epam.edgefabric.cache_node_service.service.store.CacheStore;
import com.epam.edgefabric.cache_node_service.service.store.ConcurrentMapCacheStore;
import com.epam.edgefabric.cache_node_service.service.ttl.TTLBucketManager;
import com.epam.edgefabric.cache_node_service.service.ttl.TTLService;
import com.epam.edgefabric.cache_node_service.service.write.DefaultCacheWritePolicy;
import com.epam.edgefabric.cache_node_service.util.TestTimeProvider;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ContextConfiguration;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.*;


@ContextConfiguration(classes = TestConfig.class)
@DisplayName("EdgeFabric - Active & Passive Expiration Tests")
class ActiveExpirationTest {

    private ConcurrentMap<String, CacheEntry> store;
    private CacheStore cacheStore;
    private TTLBucketManager bucketManager;
    private CacheServiceImpl cacheService;
    private TestTimeProvider timeProvider;
    private CacheEventPublisher eventPublisher;

    @BeforeEach
    void setUp() {
        store = new ConcurrentHashMap<>();
        cacheStore = new ConcurrentMapCacheStore(store);
        bucketManager = new TTLBucketManager(1000L);
        eventPublisher = mock(CacheEventPublisher.class);
        EvictionStrategy evictionStrategy = mock(EvictionStrategy.class);
        timeProvider = new TestTimeProvider();
        timeProvider.setCurrentTime(1000000L);

        TTLService ttlService = new TTLService(
                cacheStore, bucketManager, eventPublisher, evictionStrategy, timeProvider, new SimpleMeterRegistry());

        com.epam.edgefabric.cache_node_service.service.wal.WalManager walManager = org.mockito.Mockito.mock(com.epam.edgefabric.cache_node_service.service.wal.WalManager.class);
        cacheService = new CacheServiceImpl(
                cacheStore, eventPublisher, ttlService, evictionStrategy,
                new DefaultCacheWritePolicy(), new LazyExpiringReadPolicy(), timeProvider, walManager, new SimpleMeterRegistry());
    }

    @Test
    @DisplayName("Boundary: Expiry Exactly At Limit")
    void should_ExpireKeysAtBoundary() {
        String key = "boundary-key";
        long expiresAt = timeProvider.now() + 1000L;

        bucketManager.register(key, expiresAt);
        Set<String> expiredKeys = bucketManager.collectExpired(expiresAt);

        assertThat(expiredKeys).contains(key);
    }

    @Test
    @DisplayName("Expired Keys Found: TTLService should remove expired keys and update count")
    void should_RemoveExpiredKeys_When_KeysAreFound() {

        String key = "expired-key";
        CacheEntry expiredEntry=new CacheEntry.Builder()
                .key(key)
                .value("data".getBytes())
                .contentType("text/plain")
                .version(1L)
                .ttl(1000L)
                .timeProvider(timeProvider)
                .build();
        store.put(key, expiredEntry);

        CacheEventPublisher eventPublisherMock = mock(CacheEventPublisher.class);
        TTLBucketManager bucketManagerMock = mock(TTLBucketManager.class);
        EvictionStrategy evictionStrategyMock = mock(EvictionStrategy.class);
        TTLService ttlServiceWithMockedBucketManager = new TTLService(cacheStore, bucketManagerMock, eventPublisherMock, evictionStrategyMock, timeProvider, new SimpleMeterRegistry());

        // FIX: Use anyLong() instead of specific value
        when(bucketManagerMock.collectExpired(anyLong())).thenReturn(Set.of(key));

        ttlServiceWithMockedBucketManager.processExpiredEntries();

        assertThat(store).doesNotContainKey(key);
        assertThat(ttlServiceWithMockedBucketManager.getTotalExpiredCount()).isEqualTo(1);
        verify(eventPublisherMock).publishRemovals(any());
    }

    @Test
    @DisplayName("Register: Should register a key for expiration")
    void should_RegisterKey_ForExpiration() {
        String key = "register-key";
        long expiresAt = timeProvider.now() + 5000L;
        TTLBucketManager bucketManagerSpy = spy(bucketManager);
        EvictionStrategy evictionStrategyMock = mock(EvictionStrategy.class);
        TTLService ttlServiceSpy = new TTLService(
                cacheStore, bucketManagerSpy, eventPublisher, evictionStrategyMock, timeProvider, new SimpleMeterRegistry());

        ttlServiceSpy.register(key, expiresAt);
        verify(bucketManagerSpy).register(key, expiresAt);
        assertThat(bucketManagerSpy.collectExpired(expiresAt)).contains(key);
    }


    @Test
    @DisplayName("Unregister: Should unregister a key from expiration tracking")
    void should_UnregisterKey_FromExpirationTracking() {
        String key = "unregister-key";
        long expiresAt = timeProvider.now() + 5000L;
        TTLBucketManager bucketManagerSpy = spy(bucketManager);
        EvictionStrategy evictionStrategyMock = mock(EvictionStrategy.class);
        TTLService ttlServiceSpy = new TTLService(
                cacheStore, bucketManagerSpy, eventPublisher, evictionStrategyMock, timeProvider, new SimpleMeterRegistry());

        ttlServiceSpy.register(key, expiresAt);
        ttlServiceSpy.unregister(key, expiresAt);
        verify(bucketManagerSpy).unregister(key, expiresAt);
        assertThat(bucketManagerSpy.collectExpired(expiresAt)).doesNotContain(key);
    }

    @Test
    @DisplayName("Exception Handling: Should catch and log exceptions during TTL processing")
    void should_CatchAndLogException_DuringProcessing() {
        CacheEventPublisher eventPublisherMock = mock(CacheEventPublisher.class);
        TTLBucketManager bucketManagerMock = mock(TTLBucketManager.class);
        EvictionStrategy evictionStrategyMock = mock(EvictionStrategy.class);
        TTLService ttlServiceWithMockedBucketManager = new TTLService(
                cacheStore, bucketManagerMock, eventPublisherMock, evictionStrategyMock, timeProvider, new SimpleMeterRegistry());

        when(bucketManagerMock.collectExpired(anyLong())).thenThrow(new RuntimeException("Simulated exception"));

        assertDoesNotThrow(ttlServiceWithMockedBucketManager::processExpiredEntries);

        verify(eventPublisherMock, never()).publishStoreSnapshot(any());
    }


    @Test
    @DisplayName("Get Total Expired Count: Should return the correct count")
    void should_ReturnTotalExpiredCount() {
        CacheEventPublisher eventPublisherMock = mock(CacheEventPublisher.class);
        TTLBucketManager bucketManagerMock = mock(TTLBucketManager.class);
        EvictionStrategy evictionStrategyMock = mock(EvictionStrategy.class);
        TTLService ttlServiceWithMockedBucketManager = new TTLService(
                cacheStore, bucketManagerMock, eventPublisherMock, evictionStrategyMock, timeProvider, new SimpleMeterRegistry());

        ttlServiceWithMockedBucketManager.processExpiredEntries(); // Ensure no expired entries are processed

        assertThat(ttlServiceWithMockedBucketManager.getTotalExpiredCount()).isZero(); // Count should be 0
    }

    /**
     * TEST 1: Passive Expiration (No Sleep)
     */
    @Test
    @DisplayName("1. Passive Expiration: read should remove entry after TTL")
    void should_RemoveEntryPassively_When_TTLPassed() throws InterruptedException {
        String key = "passive-key";
        long ttl = 5000L;
        CacheEntry entry=new CacheEntry.Builder()
                .key(key)
                .value("data".getBytes())
                .contentType("text/plain")
                .version(1L)
                .ttl(ttl)
                .timeProvider(timeProvider)
                .build();
        store.put(key, entry);

        timeProvider.setCurrentTime(timeProvider.now() + 6000L);

        assertThat(cacheService.read(key)).isEmpty();
        assertThat(store.containsKey(key)).isFalse();
    }

    /**
     * TEST 2: Active Expiration Logic
     */
    @Test
    @DisplayName("2. Active Expiration: BucketManager should collect expired keys")
    void should_CollectExpiredKeys_When_TimeTeleported() {
        String key = "active-key";
        long expiresAt = timeProvider.now() + 1000L;
        bucketManager.register(key, expiresAt);

        long futureTime = timeProvider.now() + 2000L;
        Set<String> expiredKeys = bucketManager.collectExpired(futureTime);

        assertThat(expiredKeys).contains(key);
    }

    /**
     * TEST 3: Idempotency (EPIC 1 Requirement)
     * Using Constructor instead of Setters
     */
    @Test
    @DisplayName("3. Idempotency: Repeated writes with same data should not change state")
    void should_HandleIdempotentWrites_Correctly() throws InterruptedException {
        // Arrange
        String key = "idempotent-key";
        LoadBalancerRequest request = new LoadBalancerRequest(
                "same-data".getBytes(),
                "text/plain", 1L,null
        );

        // First Write
        cacheService.write(key, request);
        int initialSize = store.size();

        // Act - Second Write with same data
        var result = cacheService.write(key, request);

        // Assert
        // FIXED: Better way to check Enum results in AssertJ
        assertThat(result).isEqualTo(CacheWriteResult.IDEMPOTENT);

        // FIXED: SonarQube compliant assertion for Map size
        assertThat(store).hasSize(initialSize);
    }

    /**
     * TEST 4: Safety
     */
    @Test
    @DisplayName("4. Safety: read should return data if TTL has not passed")
    void should_ReturnData_When_StillValid() throws InterruptedException {
        String key = "safe-key";
        CacheEntry entry=new CacheEntry.Builder()
                .key(key)
                .value("data".getBytes())
                .contentType("text/plain")
                .version(1L)
                .ttl(10000L)
                .timeProvider(timeProvider)
                .build();
        store.put(key, entry);

        timeProvider.setCurrentTime(timeProvider.now() + 1000L);

        assertThat(cacheService.read(key)).isPresent();
        // FIXED: SonarQube compliant assertion for existing key
        assertThat(store).containsKey(key);
    }

    @Test
    @DisplayName("No Expired Keys: TTLService should log and return when no expired keys are found")
    void should_LogAndReturn_When_NoExpiredKeysFound() {
        CacheEventPublisher eventPublisherMock = mock(CacheEventPublisher.class);
        TTLBucketManager bucketManagerMock = mock(TTLBucketManager.class);
        EvictionStrategy evictionStrategyMock = mock(EvictionStrategy.class);

        TTLService ttlServiceWithMockedBucketManager = new TTLService(
                cacheStore, bucketManagerMock, eventPublisherMock, evictionStrategyMock, timeProvider, new SimpleMeterRegistry());

        when(bucketManagerMock.collectExpired(timeProvider.now())).thenReturn(Set.of());

        ttlServiceWithMockedBucketManager.processExpiredEntries();

        verify(eventPublisherMock, never()).publishStoreSnapshot(any());
        verify(bucketManagerMock).collectExpired(timeProvider.now());
    }
}

