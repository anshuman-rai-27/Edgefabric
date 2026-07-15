package com.epam.edgefabric.loadbalancer.ratelimit;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "rate-limit")
public class RateLimitProperties {

    /**
     * Unique identifier for this LB instance. Defaults to hostname.
     */
    private String instanceId = "lb-" + System.getenv().getOrDefault("HOSTNAME", "default");

    /**
     * Number of LB instances (used for fail-closed fallback).
     */
    private int instanceCount = 2;

    /**
     * Per-client write rate limit (requests per minute).
     */
    private int writeRequestsPerMinute = 100;

    /**
     * Per-client read rate limit (requests per minute).
     */
    private int readRequestsPerMinute = 500;

    /**
     * Global system-wide throughput cap (requests per second across all clients).
     */
    private int globalRequestsPerSecond = 5000;

    /**
     * If true, allow requests when MQTT sync is unavailable. If false, return 503.
     */
    private boolean failOpen = true;

    /**
     * Interval in ms between rate-limit count sync broadcasts via MQTT.
     */
    private long syncIntervalMs = 500;

    /**
     * Percentage threshold to trigger immediate broadcast (0-100).
     */
    private int thresholdBroadcastPercent = 80;

    /**
     * Time in ms after which peer data is considered stale and dropped.
     */
    private long peerStaleThresholdMs = 10000;
}

