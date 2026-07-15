package com.epam.edgefabric.loadbalancer.ratelimit;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.PrintWriter;
import java.io.StringWriter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RateLimitInterceptorTest {

    @Mock
    private DistributedRateLimitService rateLimitService;
    @Mock
    private RateLimitSyncPublisher syncPublisher;
    @Mock
    private RateLimitSyncListener syncListener;
    @Mock
    private HttpServletRequest request;
    @Mock
    private HttpServletResponse response;

    private RateLimitProperties properties;
    private RateLimitInterceptor interceptor;

    @BeforeEach
    void setUp() {
        properties = new RateLimitProperties();
        interceptor = new RateLimitInterceptor(rateLimitService, properties, syncPublisher, syncListener);
    }

    @Test
    @DisplayName("Should allow non-cache requests to pass through")
    void shouldAllowNonCacheRequests() throws Exception {
        when(request.getRequestURI()).thenReturn("/actuator/health");

        boolean result = interceptor.preHandle(request, response, new Object());

        assertThat(result).isTrue();
        verifyNoInteractions(rateLimitService);
    }

    @Test
    @DisplayName("Should allow registered-nodes endpoint to pass through")
    void shouldAllowRegisteredNodesEndpoint() throws Exception {
        when(request.getRequestURI()).thenReturn("/cache/registered-nodes");

        boolean result = interceptor.preHandle(request, response, new Object());

        assertThat(result).isTrue();
        verifyNoInteractions(rateLimitService);
    }

    @Test
    @DisplayName("Should allow request when under limit")
    void shouldAllowWhenUnderLimit() throws Exception {
        when(request.getRequestURI()).thenReturn("/cache/client-1/space1/key1");
        when(request.getMethod()).thenReturn("GET");
        when(syncPublisher.isConnected()).thenReturn(true);
        when(syncListener.isConnected()).thenReturn(true);
        when(rateLimitService.checkRateLimit("client-1", OperationType.READ))
                .thenReturn(RateLimitDecision.allow());

        boolean result = interceptor.preHandle(request, response, new Object());

        assertThat(result).isTrue();
    }

    @Test
    @DisplayName("Should return 429 with Retry-After header when rate limited")
    void shouldReturn429WhenRateLimited() throws Exception {
        when(request.getRequestURI()).thenReturn("/cache/client-1/space1/key1");
        when(request.getMethod()).thenReturn("PUT");
        when(syncPublisher.isConnected()).thenReturn(true);
        when(syncListener.isConnected()).thenReturn(true);

        StringWriter stringWriter = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(stringWriter));

        when(rateLimitService.checkRateLimit("client-1", OperationType.WRITE))
                .thenReturn(RateLimitDecision.reject("client-1", OperationType.WRITE, "per_client", 30));

        boolean result = interceptor.preHandle(request, response, new Object());

        assertThat(result).isFalse();
        verify(response).setStatus(429);
        verify(response).setHeader("Retry-After", "30");
    }

    @Test
    @DisplayName("Should allow request in fail-open mode when MQTT is down")
    void shouldAllowInFailOpenWhenMqttDown() throws Exception {
        properties.setFailOpen(true);
        when(request.getRequestURI()).thenReturn("/cache/client-1/space1/key1");
        when(request.getMethod()).thenReturn("GET");
        when(syncPublisher.isConnected()).thenReturn(false);

        boolean result = interceptor.preHandle(request, response, new Object());

        assertThat(result).isTrue();
        verifyNoInteractions(rateLimitService);
    }

    @Test
    @DisplayName("Should return 503 in fail-closed mode when MQTT is down")
    void shouldReturn503InFailClosedWhenMqttDown() throws Exception {
        properties.setFailOpen(false);
        when(request.getRequestURI()).thenReturn("/cache/client-1/space1/key1");
        when(request.getMethod()).thenReturn("GET");
        when(syncPublisher.isConnected()).thenReturn(false);

        StringWriter stringWriter = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(stringWriter));

        boolean result = interceptor.preHandle(request, response, new Object());

        assertThat(result).isFalse();
        verify(response).setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
    }

    @Test
    @DisplayName("Should identify PUT as WRITE operation")
    void shouldIdentifyPutAsWrite() throws Exception {
        when(request.getRequestURI()).thenReturn("/cache/client-1/space1/key1");
        when(request.getMethod()).thenReturn("PUT");
        when(syncPublisher.isConnected()).thenReturn(true);
        when(syncListener.isConnected()).thenReturn(true);
        when(rateLimitService.checkRateLimit("client-1", OperationType.WRITE))
                .thenReturn(RateLimitDecision.allow());

        interceptor.preHandle(request, response, new Object());

        verify(rateLimitService).checkRateLimit("client-1", OperationType.WRITE);
    }

    @Test
    @DisplayName("Should identify GET as READ operation")
    void shouldIdentifyGetAsRead() throws Exception {
        when(request.getRequestURI()).thenReturn("/cache/client-1/space1/key1");
        when(request.getMethod()).thenReturn("GET");
        when(syncPublisher.isConnected()).thenReturn(true);
        when(syncListener.isConnected()).thenReturn(true);
        when(rateLimitService.checkRateLimit("client-1", OperationType.READ))
                .thenReturn(RateLimitDecision.allow());

        interceptor.preHandle(request, response, new Object());

        verify(rateLimitService).checkRateLimit("client-1", OperationType.READ);
    }
}

