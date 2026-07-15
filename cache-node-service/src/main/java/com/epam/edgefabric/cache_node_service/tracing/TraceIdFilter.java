package com.epam.edgefabric.cache_node_service.tracing;

// AbstractTraceIdFilter inlined locally (edgefabric-core deleted in Phase 2)
import lombok.RequiredArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
@RequiredArgsConstructor
public class TraceIdFilter extends AbstractTraceIdFilter {

    // Constants re-exported for backward compatibility with existing tests
    static final String CORRELATION_ID_HEADER = AbstractTraceIdFilter.CORRELATION_ID_HEADER;
    static final String MDC_CORRELATION_KEY   = AbstractTraceIdFilter.MDC_CORRELATION_KEY;

    private final TracingProperties tracingProperties;

    @Override
    protected boolean isTracingEnabled() {
        return tracingProperties.isEnabled();
    }
}
