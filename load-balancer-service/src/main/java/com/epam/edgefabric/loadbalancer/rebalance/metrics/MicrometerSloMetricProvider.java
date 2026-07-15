package com.epam.edgefabric.loadbalancer.rebalance.metrics;

import com.epam.edgefabric.loadbalancer.rebalance.throttle.AdaptiveThrottler;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.distribution.ValueAtPercentile;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * Reads P95 latency and error rate from Micrometer metrics recorded by
 * {@link com.epam.edgefabric.loadbalancer.rebalance.service.RebalanceCacheNodeClient} during
 * migration HTTP calls. Fed into {@link AdaptiveThrottler} every 5 seconds.
 */
@Component
public class MicrometerSloMetricProvider implements AdaptiveThrottler.SloMetricProvider {

    private final Timer nodeCallTimer;
    private final Counter callErrors;
    private final Counter callTotal;

    public MicrometerSloMetricProvider(MeterRegistry registry) {
        this.nodeCallTimer = registry.timer("rebalance.node.call.duration");
        this.callErrors = registry.counter("rebalance.node.call.errors");
        this.callTotal = registry.counter("rebalance.node.call.total");
    }

    @Override
    public double getP95LatencyMs() {
        for (ValueAtPercentile vp : nodeCallTimer.takeSnapshot().percentileValues()) {
            if (vp.percentile() == 0.95) {
                return vp.value(TimeUnit.MILLISECONDS);
            }
        }
        return 0.0;
    }

    @Override
    public double getErrorRate() {
        double total = callTotal.count();
        return total == 0 ? 0.0 : callErrors.count() / total;
    }
}

