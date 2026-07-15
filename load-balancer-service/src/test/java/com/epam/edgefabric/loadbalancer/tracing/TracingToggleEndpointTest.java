package com.epam.edgefabric.loadbalancer.tracing;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("TracingToggleEndpoint Tests")
class TracingToggleEndpointTest {

    private TracingProperties tracingProperties;
    private TracingToggleEndpoint endpoint;

    @BeforeEach
    void setUp() {
        tracingProperties = new TracingProperties();
        tracingProperties.setEnabled(true);
        endpoint = new TracingToggleEndpoint(tracingProperties);
    }

    @Test
    @DisplayName("GET returns enabled=true when tracing is on by default")
    void getTracingState_returnsEnabledTrue_byDefault() {
        Map<String, Boolean> state = endpoint.getTracingState();

        assertThat(state).containsEntry("enabled", true);
    }

    @Test
    @DisplayName("GET returns enabled=false after tracing has been disabled")
    void getTracingState_returnsEnabledFalse_afterDisable() {
        tracingProperties.setEnabled(false);

        Map<String, Boolean> state = endpoint.getTracingState();

        assertThat(state).containsEntry("enabled", false);
    }

    @Test
    @DisplayName("POST with enabled=false disables tracing at runtime")
    void setTracingState_false_disablesTracing() {
        endpoint.setTracingState(false);

        assertThat(tracingProperties.isEnabled()).isFalse();
        assertThat(endpoint.getTracingState()).containsEntry("enabled", false);
    }

    @Test
    @DisplayName("POST with enabled=true re-enables tracing at runtime")
    void setTracingState_true_reEnablesTracing() {
        tracingProperties.setEnabled(false);

        endpoint.setTracingState(true);

        assertThat(tracingProperties.isEnabled()).isTrue();
        assertThat(endpoint.getTracingState()).containsEntry("enabled", true);
    }

    @Test
    @DisplayName("Toggle off then on returns to enabled state")
    void toggleOffThenOn_restoresToEnabled() {
        endpoint.setTracingState(false);
        assertThat(endpoint.getTracingState()).containsEntry("enabled", false);

        endpoint.setTracingState(true);
        assertThat(endpoint.getTracingState()).containsEntry("enabled", true);
    }

    @Test
    @DisplayName("getTracingState returns map with single 'enabled' key")
    void getTracingState_returnsSingleKeyMap() {
        Map<String, Boolean> state = endpoint.getTracingState();

        assertThat(state).hasSize(1).containsKey("enabled");
    }
}
