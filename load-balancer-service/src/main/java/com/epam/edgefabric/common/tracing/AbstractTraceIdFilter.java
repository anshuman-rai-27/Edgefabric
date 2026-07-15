package com.epam.edgefabric.common.tracing;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Shared base filter that propagates a {@code X-Correlation-ID} header into MDC
 * and the response. Subclasses only need to supply whether tracing is enabled.
 *
 * <p>All three service modules (cache-node-service, load-balancer-service,
 * service-registry) were identical copies — this class eliminates that duplication.
 */
public abstract class AbstractTraceIdFilter extends OncePerRequestFilter {

    public static final String CORRELATION_ID_HEADER = "X-Correlation-ID";
    public static final String MDC_CORRELATION_KEY = "correlationId";

    /**
     * Returns {@code true} when tracing/MDC propagation is active.
     * Implementations delegate to their module-local {@code TracingProperties}.
     */
    protected abstract boolean isTracingEnabled();

    @Override
    protected final void doFilterInternal(HttpServletRequest request,
                                          HttpServletResponse response,
                                          FilterChain filterChain) throws ServletException, IOException {
        if (!isTracingEnabled()) {
            filterChain.doFilter(request, response);
            return;
        }

        String correlationId = request.getHeader(CORRELATION_ID_HEADER);
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = UUID.randomUUID().toString();
        }

        MDC.put(MDC_CORRELATION_KEY, correlationId);
        response.setHeader(CORRELATION_ID_HEADER, correlationId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_CORRELATION_KEY);
        }
    }
}

