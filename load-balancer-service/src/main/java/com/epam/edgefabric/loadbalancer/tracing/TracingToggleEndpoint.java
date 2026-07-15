package com.epam.edgefabric.loadbalancer.tracing;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
@Endpoint(id = "tracing")
@RequiredArgsConstructor
public class TracingToggleEndpoint {

    private final TracingProperties tracingProperties;

    @ReadOperation
    public Map<String, Boolean> getTracingState() {
        return Map.of("enabled", tracingProperties.isEnabled());
    }

    @WriteOperation
    public void setTracingState(boolean enabled) {
        tracingProperties.setEnabled(enabled);
    }
}
