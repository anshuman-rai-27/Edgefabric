package com.epam.edgefabric.loadbalancer.rebalance.throttle;

public interface MigrationThrottler {
    void waitIfNeeded() throws InterruptedException;
    long getCurrentDelayMs();
    void setDelayMs(long delayMs);
    void reset();
}

