package com.epam.edgefabric.loadbalancer.ratelimit;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Sliding Window Counter implementation for rate limiting.
 * Tracks request counts in the current and previous time window,
 * then uses a weighted formula to estimate the rolling count.
 */
public class SlidingWindowCounter {

    private final long windowSizeMs;
    private final AtomicLong currentWindowStart;
    private final AtomicLong currentCount;
    private final AtomicLong previousCount;

    public SlidingWindowCounter(long windowSizeMs) {
        this.windowSizeMs = windowSizeMs;
        this.currentWindowStart = new AtomicLong(currentWindowStart());
        this.currentCount = new AtomicLong(0);
        this.previousCount = new AtomicLong(0);
    }

    /**
     * Increment the counter for the current window.
     * Handles window rollover automatically.
     */
    public void increment() {
        rolloverIfNeeded();
        currentCount.incrementAndGet();
    }

    /**
     * Get the weighted count using the sliding window formula:
     * weightedCount = currentCount + previousCount * (1 - elapsedRatio)
     */
    public double getWeightedCount() {
        rolloverIfNeeded();
        long now = System.currentTimeMillis();
        long windowStart = currentWindowStart.get();
        double elapsedRatio = (double) (now - windowStart) / windowSizeMs;
        elapsedRatio = Math.min(elapsedRatio, 1.0);

        return currentCount.get() + previousCount.get() * (1.0 - elapsedRatio);
    }

    /**
     * Get the current window count (for MQTT sync broadcast).
     */
    public long getCurrentCount() {
        rolloverIfNeeded();
        return currentCount.get();
    }

    /**
     * Get the previous window count (for MQTT sync broadcast).
     */
    public long getPreviousCount() {
        rolloverIfNeeded();
        return previousCount.get();
    }

    /**
     * Get the current window start timestamp (for MQTT sync broadcast).
     */
    public long getWindowStart() {
        rolloverIfNeeded();
        return currentWindowStart.get();
    }

    /**
     * Reset counters (used when window expires or for testing).
     */
    public void reset() {
        currentCount.set(0);
        previousCount.set(0);
        currentWindowStart.set(currentWindowStart());
    }

    private void rolloverIfNeeded() {
        long now = System.currentTimeMillis();
        long windowStart = currentWindowStart.get();
        long elapsed = now - windowStart;

        if (elapsed >= windowSizeMs) {
            // How many full windows have passed?
            long windowsPassed = elapsed / windowSizeMs;
            long newWindowStart = windowStart + (windowsPassed * windowSizeMs);

            if (currentWindowStart.compareAndSet(windowStart, newWindowStart)) {
                if (windowsPassed == 1) {
                    previousCount.set(currentCount.get());
                } else {
                    // More than one full window passed — previous is also expired
                    previousCount.set(0);
                }
                currentCount.set(0);
            }
        }
    }

    private long currentWindowStart() {
        long now = System.currentTimeMillis();
        return now - (now % windowSizeMs);
    }
}

