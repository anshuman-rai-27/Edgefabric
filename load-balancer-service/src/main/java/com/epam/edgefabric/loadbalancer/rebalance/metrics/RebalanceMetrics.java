package com.epam.edgefabric.loadbalancer.rebalance.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicReference;

@Component
public class RebalanceMetrics {

    private final Counter keysMigratedTotal;
    private final Counter batchFailuresTotal;
    private final AtomicReference<Double> progressValue = new AtomicReference<>(0.0);

    public RebalanceMetrics(MeterRegistry registry) {
        this.keysMigratedTotal = Counter.builder("rebalance.keys.migrated")
                .description("Total number of keys successfully migrated during rebalancing")
                .register(registry);

        this.batchFailuresTotal = Counter.builder("rebalance.batch.failures")
                .description("Total number of failed migration batches")
                .register(registry);

        Gauge.builder("rebalance.progress", progressValue, AtomicReference::get)
                .description("Rebalance progress from 0.0 (not started) to 1.0 (complete)")
                .register(registry);
    }

    public void recordKeysMigrated(int count) { keysMigratedTotal.increment(count); }
    public void recordBatchFailure() { batchFailuresTotal.increment(); }
    public void updateProgress(double progress) { progressValue.set(Math.clamp(progress, 0.0, 1.0)); }
    public void resetProgress() { progressValue.set(0.0); }

    public double getKeysMigratedCount() { return keysMigratedTotal.count(); }
    public double getBatchFailuresCount() { return batchFailuresTotal.count(); }
    public double getProgress() { return progressValue.get(); }
}

