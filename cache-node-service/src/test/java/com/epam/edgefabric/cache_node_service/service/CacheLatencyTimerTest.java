package com.epam.edgefabric.cache_node_service.service;

import com.epam.edgefabric.cache_node_service.dto.LoadBalancerRequest;
import com.epam.edgefabric.cache_node_service.enums.CacheWriteResult;
import com.epam.edgefabric.cache_node_service.service.eviction.EvictionStrategy;
import com.epam.edgefabric.cache_node_service.service.event.CacheEventPublisher;
import com.epam.edgefabric.cache_node_service.service.read.LazyExpiringReadPolicy;
import com.epam.edgefabric.cache_node_service.service.store.ConcurrentMapCacheStore;
import com.epam.edgefabric.cache_node_service.service.ttl.TTLService;
import com.epam.edgefabric.cache_node_service.service.wal.WalManager;
import com.epam.edgefabric.cache_node_service.service.write.DefaultCacheWritePolicy;
import com.epam.edgefabric.cache_node_service.swim.config.SwimConfig;
import com.epam.edgefabric.cache_node_service.swim.detection.FailureDetector;
import com.epam.edgefabric.cache_node_service.swim.detection.SuspicionTimer;
import com.epam.edgefabric.cache_node_service.swim.gossip.PiggybackQueue;
import com.epam.edgefabric.cache_node_service.swim.handler.MessageHandler;
import com.epam.edgefabric.cache_node_service.swim.membership.MembershipList;
import com.epam.edgefabric.cache_node_service.swim.model.Member;
import com.epam.edgefabric.cache_node_service.swim.model.MemberState;
import com.epam.edgefabric.cache_node_service.swim.model.SwimMessage;
import com.epam.edgefabric.cache_node_service.swim.transport.UdpTransport;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Verifies that Micrometer timers are registered and record observations
 * for cache_read_duration_seconds, cache_write_duration_seconds, and swim_probe_duration_seconds.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Cache Node Latency Timer Tests")
class CacheLatencyTimerTest {

    @Mock private CacheEventPublisher eventPublisher;
    @Mock private TTLService ttlService;
    @Mock private EvictionStrategy evictionStrategy;
    @Mock private WalManager walManager;

    // SWIM mocks
    @Mock private SwimConfig swimConfig;
    @Mock private MembershipList membershipList;
    @Mock private PiggybackQueue piggybackQueue;
    @Mock private SuspicionTimer suspicionTimer;
    @Mock private MessageHandler messageHandler;
    @Mock private UdpTransport udpTransport;
    @Mock private ApplicationEventPublisher appEventPublisher;
    @Mock private RestTemplate restTemplate;

    private SimpleMeterRegistry registry;
    private CacheServiceImpl cacheService;
    private FailureDetector failureDetector;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        cacheService = new CacheServiceImpl(
                new ConcurrentMapCacheStore(new ConcurrentHashMap<>()),
                eventPublisher, ttlService, evictionStrategy,
                new DefaultCacheWritePolicy(), new LazyExpiringReadPolicy(),
                System::currentTimeMillis, walManager, registry);

        failureDetector = new FailureDetector(
                restTemplate, swimConfig, membershipList, piggybackQueue, suspicionTimer,
                messageHandler, udpTransport, appEventPublisher, registry);

        lenient().when(swimConfig.getNodeId()).thenReturn("node-1");
        lenient().when(swimConfig.getBindAddress()).thenReturn("127.0.0.1");
        lenient().when(swimConfig.getAdvertiseAddress()).thenReturn("127.0.0.1");
        lenient().when(swimConfig.getSwimPort()).thenReturn(7946);
        lenient().when(swimConfig.getHttpPort()).thenReturn(8081);
        lenient().when(swimConfig.getProbeTimeout()).thenReturn(5);
        lenient().when(swimConfig.getIndirectProbeTimeout()).thenReturn(5);
        lenient().when(swimConfig.getIndirectProbes()).thenReturn(3);
        lenient().when(swimConfig.getDeadNodeReclaimTime()).thenReturn(30_000L);
        lenient().when(swimConfig.getSeedNodes()).thenReturn(List.of());
        lenient().when(membershipList.getActiveSize()).thenReturn(1);
        lenient().when(piggybackQueue.getUpdatesForMessage(anyInt(), anyInt())).thenReturn(List.of());
    }

    // ── CacheServiceImpl ────────────────────────────────────────────────

    @ParameterizedTest(name = "timer ''{0}'' is registered on startup")
    @ValueSource(strings = {
            "cache_read_duration_seconds",
            "cache_write_duration_seconds",
            "swim_probe_duration_seconds"
    })
    void allTimers_shouldBeRegisteredOnStartup(String timerName) {
        assertThat(registry.find(timerName).timer()).isNotNull();
    }

    @Test
    @DisplayName("read() records one timer observation")
    void read_shouldRecordTimerObservation() throws InterruptedException {
        cacheService.read("test-key");

        Timer timer = registry.find("cache_read_duration_seconds").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("write() records one timer observation on CREATED")
    void write_shouldRecordTimerObservation() throws InterruptedException {
        LoadBalancerRequest req = new LoadBalancerRequest("val".getBytes(), "text/plain", 1L, null);

        cacheService.write("new-key", req);

        Timer timer = registry.find("cache_write_duration_seconds").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("write() records timer even for IDEMPOTENT (no-persist) path")
    void write_idempotentPath_shouldRecordTimer() throws InterruptedException {
        LoadBalancerRequest req = new LoadBalancerRequest("val".getBytes(), "text/plain", 1L, null);
        cacheService.write("dup-key", req);  // CREATED
        cacheService.write("dup-key", req);  // IDEMPOTENT (same version, same data)

        Timer timer = registry.find("cache_write_duration_seconds").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("multiple reads accumulate cache_read timer count")
    void multipleReads_shouldAccumulateTimerCount() throws InterruptedException {
        cacheService.read("k1");
        cacheService.read("k2");
        cacheService.read("k3");

        Timer timer = registry.find("cache_read_duration_seconds").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(3);
    }

    @Test
    @DisplayName("write() records timer for UPDATED path")
    void write_updatedPath_shouldRecordTimer() throws InterruptedException {
        LoadBalancerRequest req1 = new LoadBalancerRequest("v1".getBytes(), "text/plain", 1L, null);
        LoadBalancerRequest req2 = new LoadBalancerRequest("v2".getBytes(), "text/plain", 2L, null);

        CacheWriteResult r1 = cacheService.write("upd-key", req1);
        CacheWriteResult r2 = cacheService.write("upd-key", req2);

        assertThat(r1).isEqualTo(CacheWriteResult.CREATED);
        assertThat(r2).isEqualTo(CacheWriteResult.UPDATED);

        Timer timer = registry.find("cache_write_duration_seconds").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(2);
    }

    // ── FailureDetector ─────────────────────────────────────────────────

    @Test
    @DisplayName("probeCycle() records timer when target is available and probe succeeds")
    void probeCycle_withTarget_shouldRecordTimer() {
        Member target = new Member("node-2", "10.0.0.2", 7947, 8081, MemberState.ALIVE, 1);

        when(suspicionTimer.checkExpiredTimers()).thenReturn(List.of());
        when(membershipList.getNextProbeTarget()).thenReturn(target);
        when(messageHandler.nextSequenceNumber()).thenReturn(1L);
        when(messageHandler.expectAck(1L))
                .thenReturn(CompletableFuture.completedFuture(mock(SwimMessage.class)));

        ReflectionTestUtils.invokeMethod(failureDetector, "probeCycle");

        Timer timer = registry.find("swim_probe_duration_seconds").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("probeCycle() records timer when target is null (no active peers)")
    void probeCycle_noTarget_shouldNotRecordTimer() {
        when(suspicionTimer.checkExpiredTimers()).thenReturn(List.of());
        when(membershipList.getNextProbeTarget()).thenReturn(null);

        ReflectionTestUtils.invokeMethod(failureDetector, "probeCycle");

        Timer timer = registry.find("swim_probe_duration_seconds").timer();
        // Timer exists (registered at construction) but has 0 recordings since no probe ran
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isZero();
    }

    @Test
    @DisplayName("probeCycle() records timer even when probe leads to SUSPECT")
    void probeCycle_allProbesFail_shouldRecordTimer() {
        Member target = new Member("node-x", "10.0.0.9", 7947, 8081, MemberState.ALIVE, 1);

        when(suspicionTimer.checkExpiredTimers()).thenReturn(List.of());
        when(membershipList.getNextProbeTarget()).thenReturn(target);
        when(messageHandler.nextSequenceNumber()).thenReturn(99L);
        when(messageHandler.expectAck(99L)).thenReturn(new CompletableFuture<>());
        when(membershipList.getRandomMembers(3, "node-x")).thenReturn(List.of());
        when(membershipList.markSuspect("node-x")).thenReturn(null);

        ReflectionTestUtils.invokeMethod(failureDetector, "probeCycle");

        Timer timer = registry.find("swim_probe_duration_seconds").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("multiple probe cycles accumulate swim_probe timer count")
    void probeCycle_multipleCycles_accumulateCount() {
        Member target = new Member("node-3", "10.0.0.3", 7947, 8081, MemberState.ALIVE, 1);

        when(suspicionTimer.checkExpiredTimers()).thenReturn(List.of());
        when(membershipList.getNextProbeTarget()).thenReturn(target);
        when(messageHandler.nextSequenceNumber()).thenReturn(10L, 11L, 12L);
        when(messageHandler.expectAck(anyLong()))
                .thenReturn(CompletableFuture.completedFuture(mock(SwimMessage.class)));

        ReflectionTestUtils.invokeMethod(failureDetector, "probeCycle");
        ReflectionTestUtils.invokeMethod(failureDetector, "probeCycle");
        ReflectionTestUtils.invokeMethod(failureDetector, "probeCycle");

        Timer timer = registry.find("swim_probe_duration_seconds").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(3);
    }

}
