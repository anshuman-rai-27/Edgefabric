package com.epam.edgefabric.loadbalancer.ratelimit;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Intercepts all /cache/{clientId}/{cacheSpace}/{key} requests and applies
 * distributed rate limiting before they reach the controller.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RateLimitInterceptor implements HandlerInterceptor {

    private final DistributedRateLimitService rateLimitService;
    private final RateLimitProperties properties;
    private final RateLimitSyncPublisher syncPublisher;
    private final RateLimitSyncListener syncListener;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String path = request.getRequestURI();

        if (!path.startsWith("/cache/") || path.equals("/cache/registered-nodes")) {
            return true;
        }

        String[] segments = path.split("/");
        if (segments.length < 5) {
            // Not a valid cache operation URL, let it pass
            return true;
        }
        String clientId = segments[2]; // /cache/{clientId}/...

        // Determine operation type from HTTP method
        OperationType operationType = resolveOperationType(request.getMethod());
        if (operationType == null) {
            return true; // Non-read/write methods pass through
        }

        // Fail-open / fail-closed check for MQTT connectivity
        if (!isMqttSyncHealthy()) {
            return handleMqttUnavailable(request, response, clientId);
        }

        // Perform rate-limit check
        RateLimitDecision decision = rateLimitService.checkRateLimit(clientId, operationType);

        if (!decision.isAllowed()) {
            response.setStatus(429);
            response.setHeader("Retry-After", String.valueOf(decision.getRetryAfterSeconds()));
            response.setContentType("application/json");
            response.getWriter().write(String.format(
                    "{\"status\":429,\"error\":\"Too Many Requests\",\"message\":\"Rate limit exceeded for clientId=%s, reason=%s\",\"retryAfter\":%d}",
                    clientId, decision.getReason(), decision.getRetryAfterSeconds()));
            log.warn("Rate limited: clientId={}, operation={}, reason={}",
                    clientId, operationType, decision.getReason());
            return false;
        }

        return true;
    }

    private OperationType resolveOperationType(String method) {
        return switch (method.toUpperCase()) {
            case "PUT", "POST", "DELETE" -> OperationType.WRITE;
            case "GET" -> OperationType.READ;
            default -> null;
        };
    }

    private boolean isMqttSyncHealthy() {
        return syncPublisher.isConnected() && syncListener.isConnected();
    }

    private boolean handleMqttUnavailable(HttpServletRequest request, HttpServletResponse response,
                                           String clientId) throws Exception {
        if (properties.isFailOpen()) {
            log.warn("MQTT sync unavailable, fail-open mode: allowing request for clientId={}, path={}",
                    clientId, request.getRequestURI());
            return true;
        } else {
            log.error("MQTT sync unavailable, fail-closed mode: rejecting request for clientId={}", clientId);
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setContentType("application/json");
            response.getWriter().write(
                    "{\"status\":503,\"error\":\"Service Unavailable\",\"message\":\"Rate limit sync unavailable\"}");
            return false;
        }
    }
}


