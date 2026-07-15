package com.epam.edgefabric.loadbalancer.ratelimit;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Observability for rate limiting. Increments lb_rate_limit_exceeded_total
 * with tags: clientId, operation, reason.
 */
@Component
public class RateLimitMetrics {

    private final MeterRegistry meterRegistry;

    public RateLimitMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /**
     * Record a rate-limit rejection event.
     *
     * @param clientId  the client that was rejected
     * @param operation READ or WRITE
     * @param reason    "per_client" or "global_cap"
     */
    public void recordRejection(String clientId, OperationType operation, String reason) {
        Counter.builder("lb_rate_limit_exceeded_total")
                .description("Total number of rate-limited requests")
                .tag("clientId", clientId)
                .tag("operation", operation.name().toLowerCase())
                .tag("reason", reason)
                .register(meterRegistry)
                .increment();
    }
}

