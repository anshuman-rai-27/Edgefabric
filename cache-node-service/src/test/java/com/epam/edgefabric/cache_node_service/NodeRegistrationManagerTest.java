package com.epam.edgefabric.cache_node_service;

import com.epam.edgefabric.cache_node_service.swim.config.SwimConfig;
import com.epam.edgefabric.cache_node_service.swim.event.MembershipEvent;
import com.epam.edgefabric.cache_node_service.swim.membership.MembershipList;
import com.epam.edgefabric.cache_node_service.swim.model.Member;
import com.epam.edgefabric.cache_node_service.swim.model.MemberState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpEntity;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NodeRegistrationManagerTest {

    @Mock
    private RestTemplate restTemplate;

    @Mock
    private SwimConfig swimConfig;

    @Mock
    private MembershipList membershipList;

    private NodeRegistrationManager manager;

    @BeforeEach
    void setUp() {
        manager = new NodeRegistrationManager(restTemplate, swimConfig, membershipList);
        ReflectionTestUtils.setField(manager, "registryUrl", "http://registry:8090");
        ReflectionTestUtils.setField(manager, "host", "10.0.0.1");
        ReflectionTestUtils.setField(manager, "port", 8081);
        ReflectionTestUtils.setField(manager, "maxAttempts", 3);
        ReflectionTestUtils.setField(manager, "retryDelayMs", 1L);
        ReflectionTestUtils.setField(manager, "minReRegisterIntervalMs", 5000L);
        // Note: swimConfig.getNodeId() is NOT stubbed globally to avoid UnnecessaryStubbingException.
        // Tests that exercise code paths invoking getNodeId() stub it locally.
    }

    // -------------------------------------------------------------------------
    // resolveHost
    // -------------------------------------------------------------------------

    // Explicit non-loopback host must be returned unchanged
    @Test
    void resolveHost_shouldReturnConfiguredHostWhenNotLoopback() {
        String result = (String) ReflectionTestUtils.invokeMethod(manager, "resolveHost", "10.0.0.5");
        assertThat(result).isEqualTo("10.0.0.5");
    }

    // "localhost" triggers the auto-detection branch — result must be non-null
    // (either a real routable IP was detected, or the method falls back to the configured value)
    @Test
    void resolveHost_shouldProduceNonNullResultForLocalhost() {
        String result = (String) ReflectionTestUtils.invokeMethod(manager, "resolveHost", "localhost");
        assertThat(result).isNotNull();
    }

    // "127.0.0.1" also triggers auto-detection — result must be non-null
    @Test
    void resolveHost_shouldProduceNonNullResultForLoopbackIp() {
        String result = (String) ReflectionTestUtils.invokeMethod(manager, "resolveHost", "127.0.0.1");
        assertThat(result).isNotNull();
    }

    // -------------------------------------------------------------------------
    // register (private, via ReflectionTestUtils.invokeMethod)
    // -------------------------------------------------------------------------

    // Successful on first attempt — restTemplate called exactly once
    @Test
    void register_shouldSucceedOnFirstAttempt() {
        when(swimConfig.getNodeId()).thenReturn("node-test");
        Member self = new Member("node-test", "10.0.0.1", 7946, 8081, MemberState.ALIVE, 1);
        when(membershipList.getSelf()).thenReturn(self);
        when(restTemplate.postForEntity(anyString(), any(HttpEntity.class), eq(Void.class)))
                .thenReturn(ResponseEntity.ok().build());

        ReflectionTestUtils.invokeMethod(manager, "register");

        verify(restTemplate, times(1)).postForEntity(anyString(), any(HttpEntity.class), eq(Void.class));
    }

    // Retries on failure, succeeds on second attempt
    @Test
    void register_shouldRetryOnFailureAndSucceed() {
        when(swimConfig.getNodeId()).thenReturn("node-test");
        Member self = new Member("node-test", "10.0.0.1", 7946, 8081, MemberState.ALIVE, 2);
        when(membershipList.getSelf()).thenReturn(self);
        when(restTemplate.postForEntity(anyString(), any(HttpEntity.class), eq(Void.class)))
                .thenThrow(new RestClientException("timeout"))
                .thenReturn(ResponseEntity.ok().build());

        ReflectionTestUtils.invokeMethod(manager, "register");

        verify(restTemplate, times(2)).postForEntity(anyString(), any(HttpEntity.class), eq(Void.class));
    }

    // Exhausts all attempts when REST always fails
    @Test
    void register_shouldExhaustMaxAttemptsOnPersistentFailure() {
        when(swimConfig.getNodeId()).thenReturn("node-test");
        Member self = new Member("node-test", "10.0.0.1", 7946, 8081, MemberState.ALIVE, 3);
        when(membershipList.getSelf()).thenReturn(self);
        when(restTemplate.postForEntity(anyString(), any(HttpEntity.class), eq(Void.class)))
                .thenThrow(new RestClientException("always-down"));

        ReflectionTestUtils.invokeMethod(manager, "register");

        verify(restTemplate, times(3)).postForEntity(anyString(), any(HttpEntity.class), eq(Void.class));
    }

    // getSelf() returning null → incarnation defaults to 0, registration still proceeds
    @Test
    void register_shouldUseIncarnationZeroWhenSelfIsNull() {
        when(swimConfig.getNodeId()).thenReturn("node-test");
        when(membershipList.getSelf()).thenReturn(null);
        when(restTemplate.postForEntity(anyString(), any(HttpEntity.class), eq(Void.class)))
                .thenReturn(ResponseEntity.ok().build());

        ReflectionTestUtils.invokeMethod(manager, "register");

        verify(restTemplate, times(1)).postForEntity(anyString(), any(HttpEntity.class), eq(Void.class));
    }

    // -------------------------------------------------------------------------
    // onSelfRefuted
    // -------------------------------------------------------------------------

    // Non-SELF_REFUTED events are silently ignored
    @Test
    void onSelfRefuted_shouldIgnoreNonSelfRefutedEvents() {
        Member member = new Member("node-test", "10.0.0.1", 7946, 8081, MemberState.ALIVE, 1);
        MembershipEvent event = MembershipEvent.joined(this, member);

        manager.onSelfRefuted(event);

        verifyNoInteractions(restTemplate);
    }

    // Event for a different node ID is ignored
    @Test
    void onSelfRefuted_shouldIgnoreEventForDifferentNode() {
        when(swimConfig.getNodeId()).thenReturn("node-test");
        Member otherMember = new Member("other-node", "10.0.0.2", 7947, 8082, MemberState.SUSPECT, 1);
        MembershipEvent event = MembershipEvent.selfRefuted(this, otherMember);

        manager.onSelfRefuted(event);

        verifyNoInteractions(restTemplate);
    }

    // SELF_REFUTED event with null member is ignored (null-guard before getSwimNodeId check)
    @Test
    void onSelfRefuted_shouldIgnoreEventWithNullMember() {
        MembershipEvent event = new MembershipEvent(this,
                MembershipEvent.EventType.SELF_REFUTED, null, MemberState.SUSPECT);

        manager.onSelfRefuted(event);

        verifyNoInteractions(restTemplate);
    }

    // Cooldown prevents re-registration when minReRegisterIntervalMs has not elapsed
    @Test
    void onSelfRefuted_shouldSkipRegistrationWhenWithinCooldown() {
        when(swimConfig.getNodeId()).thenReturn("node-test");
        ReflectionTestUtils.setField(manager, "lastReRegisterAttemptAtMs", System.currentTimeMillis());

        Member self = new Member("node-test", "10.0.0.1", 7946, 8081, MemberState.SUSPECT, 1);
        MembershipEvent event = MembershipEvent.selfRefuted(this, self);

        manager.onSelfRefuted(event);

        verifyNoInteractions(restTemplate);
    }

    // Registration fires when cooldown has elapsed
    @Test
    void onSelfRefuted_shouldTriggerRegistrationAfterCooldown() {
        when(swimConfig.getNodeId()).thenReturn("node-test");
        ReflectionTestUtils.setField(manager, "lastReRegisterAttemptAtMs",
                System.currentTimeMillis() - 60_000L);

        Member self = new Member("node-test", "10.0.0.1", 7946, 8081, MemberState.SUSPECT, 2);
        when(membershipList.getSelf()).thenReturn(self);
        when(restTemplate.postForEntity(anyString(), any(HttpEntity.class), eq(Void.class)))
                .thenReturn(ResponseEntity.ok().build());

        MembershipEvent event = MembershipEvent.selfRefuted(this, self);
        manager.onSelfRefuted(event);

        verify(restTemplate, atLeastOnce()).postForEntity(anyString(), any(HttpEntity.class), eq(Void.class));
    }

    // -------------------------------------------------------------------------
    // waitBeforeRetry (private)
    // -------------------------------------------------------------------------

    // Interrupted thread sets interrupt flag and returns false
    @Test
    void waitBeforeRetry_shouldReturnFalseAndRestoreInterruptFlagWhenInterrupted() {
        ReflectionTestUtils.setField(manager, "retryDelayMs", 5000L);

        Thread.currentThread().interrupt();
        Boolean result = ReflectionTestUtils.invokeMethod(manager, "waitBeforeRetry", "node-test");

        assertThat(result).isFalse();
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        Thread.interrupted(); // clear for subsequent tests
    }

    // Short delay completes normally and returns true
    @Test
    void waitBeforeRetry_shouldReturnTrueOnSuccessfulSleep() {
        ReflectionTestUtils.setField(manager, "retryDelayMs", 1L);

        Boolean result = ReflectionTestUtils.invokeMethod(manager, "waitBeforeRetry", "node-test");

        assertThat(result).isTrue();
    }
}
