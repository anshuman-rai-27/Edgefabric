package com.epam.edgefabric.loadbalancer.rebalance.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "rebalance")
public class RebalanceProperties {

    private boolean enabled = true;
    private long debounceMs = 5000;
    private int maxConcurrentStreams = 2;
    private int batchSize = 100;
    private long batchDelayMs = 10;
    private long maxBandwidthBytes = 52_428_800L;
    private long sloP95ThresholdMs = 25;
    private double sloErrorRateThreshold = 0.005;
    private int retryMaxBatchAttempts = 3;
    private int retryMaxTaskAttempts = 5;
    private long retryBaseBackoffMs = 1000;
    private long cleanupDelaySeconds = 300;
    private long circuitBreakerTimeoutMs = 600_000L;
    private int keyPageSize = 1000;
    private int executorCorePoolSize = 5;
    private int executorMaxPoolSize = 10;
    private int executorQueueCapacity = 1000;

    /** Maximum number of status-poll attempts before timing out a push-range task (default 300 × 2s = 10 min). */
    private int pushRangeMaxPollAttempts = 300;
    /** Milliseconds to wait between consecutive push-status polls. */
    private long pushRangePollIntervalMs = 2000L;
}

