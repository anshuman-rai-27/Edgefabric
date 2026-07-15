package com.epam.edgefabric.loadbalancer.ratelimit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitPropertiesTest {

    @Test
    @DisplayName("Should have correct default values")
    void shouldHaveCorrectDefaults() {
        RateLimitProperties props = new RateLimitProperties();

        assertThat(props.getInstanceCount()).isEqualTo(2);
        assertThat(props.getWriteRequestsPerMinute()).isEqualTo(100);
        assertThat(props.getReadRequestsPerMinute()).isEqualTo(500);
        assertThat(props.getGlobalRequestsPerSecond()).isEqualTo(5000);
        assertThat(props.isFailOpen()).isTrue();
        assertThat(props.getSyncIntervalMs()).isEqualTo(500);
        assertThat(props.getThresholdBroadcastPercent()).isEqualTo(80);
        assertThat(props.getPeerStaleThresholdMs()).isEqualTo(10000);
    }

    @Test
    @DisplayName("Write limit should be <= 20% of read limit by default (AC5)")
    void writeLimitShouldBe20PercentOfReadLimit() {
        RateLimitProperties props = new RateLimitProperties();
        double ratio = (double) props.getWriteRequestsPerMinute() / props.getReadRequestsPerMinute();
        assertThat(ratio).isLessThanOrEqualTo(0.20);
    }

    @Test
    @DisplayName("Should allow overriding all properties")
    void shouldAllowOverridingProperties() {
        RateLimitProperties props = new RateLimitProperties();
        props.setInstanceId("lb-custom");
        props.setInstanceCount(5);
        props.setWriteRequestsPerMinute(200);
        props.setReadRequestsPerMinute(1000);
        props.setGlobalRequestsPerSecond(10000);
        props.setFailOpen(false);
        props.setSyncIntervalMs(1000);
        props.setPeerStaleThresholdMs(30000);

        assertThat(props.getInstanceId()).isEqualTo("lb-custom");
        assertThat(props.getInstanceCount()).isEqualTo(5);
        assertThat(props.getWriteRequestsPerMinute()).isEqualTo(200);
        assertThat(props.getReadRequestsPerMinute()).isEqualTo(1000);
        assertThat(props.getGlobalRequestsPerSecond()).isEqualTo(10000);
        assertThat(props.isFailOpen()).isFalse();
        assertThat(props.getSyncIntervalMs()).isEqualTo(1000);
        assertThat(props.getPeerStaleThresholdMs()).isEqualTo(30000);
    }
}

