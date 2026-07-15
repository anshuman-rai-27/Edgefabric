package com.epam.edgefabric.loadbalancer.rebalance.throttle;

import com.epam.edgefabric.loadbalancer.rebalance.config.RebalanceProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

@Component
@Slf4j
public class AdaptiveThrottler implements MigrationThrottler {

    private static final long MIN_DELAY_MS = 1;
    private static final long MAX_DELAY_MS = 1000;

    private final RebalanceProperties properties;
    private final SloMetricProvider sloMetricProvider;
    private final AtomicLong batchDelayMs;
    private final AtomicInteger consecutiveLowCount = new AtomicInteger(0);

    public AdaptiveThrottler(RebalanceProperties properties, SloMetricProvider sloMetricProvider) {
        this.properties = properties;
        this.sloMetricProvider = sloMetricProvider;
        this.batchDelayMs = new AtomicLong(properties.getBatchDelayMs());
    }

    public interface SloMetricProvider {
        double getP95LatencyMs();
        double getErrorRate();
    }

    @Scheduled(fixedRate = 5000)
    public void adjustThrottling() {
        double p95 = sloMetricProvider.getP95LatencyMs();
        double errorRate = sloMetricProvider.getErrorRate();
        long threshold = properties.getSloP95ThresholdMs();
        double errorThreshold = properties.getSloErrorRateThreshold();
        long currentDelay = batchDelayMs.get();

        if (p95 > threshold * 0.8 || errorRate > errorThreshold) {
            consecutiveLowCount.set(0);
            long newDelay = Math.min(currentDelay * 2, MAX_DELAY_MS);
            batchDelayMs.set(newDelay);
            log.warn("SLO pressure detected (p95={}ms). Throttling to {}ms delay",
                    String.format("%.1f", p95), newDelay);
        } else if (p95 < threshold * 0.5) {
            if (consecutiveLowCount.incrementAndGet() >= 2) {
                long newDelay = Math.max(currentDelay / 2, MIN_DELAY_MS);
                batchDelayMs.set(newDelay);
                consecutiveLowCount.set(0);
                log.debug("SLO headroom stable (p95={}ms). Accelerating to {}ms delay",
                        String.format("%.1f", p95), newDelay);
            }
        } else {
            consecutiveLowCount.set(0);
        }
    }

    @Override
    public void waitIfNeeded() throws InterruptedException {
        long delay = batchDelayMs.get();
        if (delay > 0) Thread.sleep(delay);
    }

    @Override public long getCurrentDelayMs() { return batchDelayMs.get(); }

    @Override
    public void setDelayMs(long delayMs) {
        long clamped = Math.clamp(delayMs, MIN_DELAY_MS, MAX_DELAY_MS);
        batchDelayMs.set(clamped);
        log.info("Throttle delay manually set to {}ms", clamped);
    }

    @Override
    public void reset() { batchDelayMs.set(properties.getBatchDelayMs()); }
}

