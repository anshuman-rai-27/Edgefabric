package com.epam.edgefabric.cache_node_service.service;

import com.epam.edgefabric.cache_node_service.swim.event.MembershipEvent;
import com.epam.edgefabric.cache_node_service.swim.model.Member;
import com.epam.edgefabric.cache_node_service.swim.model.MemberState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ServiceRegistryNotifierTest {

    @Mock
    private RestTemplate restTemplate;

    private ServiceRegistryNotifier notifier;

    @BeforeEach
    void setUp() {
        notifier = new ServiceRegistryNotifier(restTemplate);
        ReflectionTestUtils.setField(notifier, "registryUrl", "http://registry:8761");
        ReflectionTestUtils.setField(notifier, "maxRetryAttempts", 3);
        ReflectionTestUtils.setField(notifier, "retryDelayMs", 1L);
    }

    private void mockRemovedResponse(String... removedNodes) {
        when(restTemplate.exchange(
                eq("http://registry:8761/deregister"),
                eq(HttpMethod.DELETE),
                any(HttpEntity.class),
                eq(Map.class)
        )).thenReturn(ResponseEntity.ok(Map.of("removed", List.of(removedNodes))));
    }

    private void mockRawResponse(Map<String, ?> body) {
        when(restTemplate.exchange(
                eq("http://registry:8761/deregister"),
                eq(HttpMethod.DELETE),
                any(HttpEntity.class),
                eq(Map.class)
        )).thenReturn(ResponseEntity.ok(body));
    }

    // Verifies non-terminal membership events are ignored.
    @Test
    void onMemberDead_shouldIgnoreNonTerminalEvents() {
        Member member = new Member("node-1", "10.0.0.1", 7946, 8080, MemberState.ALIVE, 1);
        MembershipEvent event = MembershipEvent.joined(this, member);

        notifier.onMemberDead(event);

        verifyNoInteractions(restTemplate);
    }

    // Verifies that a DEAD event with a null member is safely ignored (no NPE, no SR call).
    @Test
    void onMemberDead_shouldIgnoreDeadEventWithNullMember() {
        MembershipEvent event = MembershipEvent.dead(this, null);

        notifier.onMemberDead(event);

        verifyNoInteractions(restTemplate);
    }

    // Verifies successful deregistration sends List<Map> of node IDs.
    @Test
    void notifyServiceRegistry_shouldSendNodeIdAsList() {
        mockRemovedResponse("node-1");

        ReflectionTestUtils.invokeMethod(notifier, "notifyServiceRegistry", "node-1", 4);

        ArgumentCaptor<HttpEntity<?>> entityCaptor = ArgumentCaptor.forClass((Class) HttpEntity.class);
        verify(restTemplate).exchange(
                eq("http://registry:8761/deregister"),
                eq(HttpMethod.DELETE),
                entityCaptor.capture(),
                eq(Map.class)
        );

        Object body = entityCaptor.getValue().getBody();
        assertInstanceOf(List.class, body);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> requests = (List<Map<String, Object>>) body;
        assertEquals(1, requests.size());
        assertEquals("node-1", requests.get(0).get("nodeId"));
        assertEquals(4, requests.get(0).get("incarnation"));
    }

    // Verifies retry logic eventually succeeds after a transient REST failure.
    @Test
    void notifyServiceRegistryWithRetry_shouldRetryThenSucceed() {
        when(restTemplate.exchange(anyString(), eq(HttpMethod.DELETE), any(HttpEntity.class), eq(Map.class)))
                .thenThrow(new RestClientException("temporary"))
                .thenReturn(ResponseEntity.ok(Map.of("removed", List.of("node-2"))));

        ReflectionTestUtils.invokeMethod(notifier, "notifyServiceRegistryWithRetry", "node-2", 2);

        verify(restTemplate, times(2)).exchange(anyString(), eq(HttpMethod.DELETE), any(HttpEntity.class), eq(Map.class));
    }

    // Verifies retry logic stops after max attempts when failures persist.
    @Test
    void notifyServiceRegistryWithRetry_shouldStopAfterMaxAttempts() {
        ReflectionTestUtils.setField(notifier, "maxRetryAttempts", 2);
        when(restTemplate.exchange(anyString(), eq(HttpMethod.DELETE), any(HttpEntity.class), eq(Map.class)))
                .thenThrow(new RestClientException("always-down"));

        ReflectionTestUtils.invokeMethod(notifier, "notifyServiceRegistryWithRetry", "node-3", 3);

        verify(restTemplate, times(2)).exchange(anyString(), eq(HttpMethod.DELETE), any(HttpEntity.class), eq(Map.class));
    }

    // Verifies retry loop exits promptly when thread is interrupted during backoff.
    @Test
    void notifyServiceRegistryWithRetry_shouldExitWhenInterrupted() {
        ReflectionTestUtils.setField(notifier, "maxRetryAttempts", 5);
        ReflectionTestUtils.setField(notifier, "retryDelayMs", 250L);
        when(restTemplate.exchange(anyString(), eq(HttpMethod.DELETE), any(HttpEntity.class), eq(Map.class)))
                .thenThrow(new RestClientException("down"));

        Thread.currentThread().interrupt();
        ReflectionTestUtils.invokeMethod(notifier, "notifyServiceRegistryWithRetry", "node-4", 7);

        verify(restTemplate, times(1)).exchange(anyString(), eq(HttpMethod.DELETE), any(HttpEntity.class), eq(Map.class));
        assertTrue(Thread.currentThread().isInterrupted());
        assertTrue(Thread.interrupted());
    }

    // Verifies response handling when nodeId is NOT in the removed list.
    @Test
    void notifyServiceRegistry_shouldWarnWhenNodeNotInRemovedList() {
        mockRemovedResponse("other-node");

        assertDoesNotThrow(() ->
                ReflectionTestUtils.invokeMethod(notifier, "notifyServiceRegistry", "node-5", 5));
    }

    // Verifies response handling when response body is null.
    @Test
    void notifyServiceRegistry_shouldHandleNullResponseBody() {
        mockRawResponse(null);

        assertDoesNotThrow(() ->
                ReflectionTestUtils.invokeMethod(notifier, "notifyServiceRegistry", "node-6", 6));
    }

    // Verifies onMemberDead calls deregister endpoint for DEAD events.
    @Test
    void onMemberDead_shouldTriggerNotificationForDeadEvent() {
        Member deadMember = new Member("dead-node", "10.0.0.10", 7946, 8080, MemberState.DEAD, 5);
        MembershipEvent event = MembershipEvent.dead(this, deadMember);

        when(restTemplate.exchange(anyString(), eq(HttpMethod.DELETE), any(HttpEntity.class), eq(Map.class)))
                .thenReturn(ResponseEntity.ok(Map.of("removed", List.of("dead-node"))));

        notifier.onMemberDead(event);

        verify(restTemplate).exchange(anyString(), eq(HttpMethod.DELETE), any(HttpEntity.class), eq(Map.class));
    }

    // Verifies onMemberDead calls deregister endpoint for graceful LEFT events as well.
    @Test
    void onMemberDead_shouldTriggerNotificationForLeftEvent() {
        Member leftMember = new Member("left-node", "10.0.0.11", 7946, 8080, MemberState.LEFT, 6);
        MembershipEvent event = MembershipEvent.left(this, leftMember);

        when(restTemplate.exchange(anyString(), eq(HttpMethod.DELETE), any(HttpEntity.class), eq(Map.class)))
                .thenReturn(ResponseEntity.ok(Map.of("removed", List.of("left-node"))));

        notifier.onMemberDead(event);

        verify(restTemplate).exchange(anyString(), eq(HttpMethod.DELETE), any(HttpEntity.class), eq(Map.class));
    }

    // Verifies response handling when 'removed' key is missing from response.
    @Test
    void notifyServiceRegistry_shouldHandleResponseWithoutRemovedKey() {
        mockRawResponse(Map.of("status", List.of("ok")));

        assertDoesNotThrow(() ->
                ReflectionTestUtils.invokeMethod(notifier, "notifyServiceRegistry", "node-7", 7));
    }

    // Verifies the incarnation+1 fallback: when SR doesn't confirm removal at the
    // SWIM-known incarnation, the notifier retries with incarnation+1 and succeeds.
    @Test
    void notifyServiceRegistryWithRetry_shouldSucceedOnIncrementedIncarnation() {
        when(restTemplate.exchange(anyString(), eq(HttpMethod.DELETE), any(HttpEntity.class), eq(Map.class)))
                .thenReturn(ResponseEntity.ok(Map.of("removed", List.of("other-node")))) // inc=5: not confirmed
                .thenReturn(ResponseEntity.ok(Map.of("removed", List.of("node-8"))));    // inc=6: confirmed

        ReflectionTestUtils.invokeMethod(notifier, "notifyServiceRegistryWithRetry", "node-8", 5);

        verify(restTemplate, times(2)).exchange(anyString(), eq(HttpMethod.DELETE), any(HttpEntity.class), eq(Map.class));
    }

    // Verifies that when both incarnations consistently return false (node not confirmed
    // removed), the notifier exhausts all retry attempts and exits gracefully.
    @Test
    void notifyServiceRegistryWithRetry_shouldExhaustRetriesWhenBothIncarnationsUnconfirmed() {
        ReflectionTestUtils.setField(notifier, "maxRetryAttempts", 2);
        when(restTemplate.exchange(anyString(), eq(HttpMethod.DELETE), any(HttpEntity.class), eq(Map.class)))
                .thenReturn(ResponseEntity.ok(Map.of("removed", List.of())));

        ReflectionTestUtils.invokeMethod(notifier, "notifyServiceRegistryWithRetry", "node-9", 3);

        // 2 incarnation tries (inc=3, inc=4) × 2 attempts = 4 total calls
        verify(restTemplate, times(4)).exchange(anyString(), eq(HttpMethod.DELETE), any(HttpEntity.class), eq(Map.class));
    }
}
