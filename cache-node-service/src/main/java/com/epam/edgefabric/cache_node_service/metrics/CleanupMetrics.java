package com.epam.edgefabric.cache_node_service.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Prometheus metrics for the post-rebalance cleanup system.
 *
 * <p>Exposed via {@code /actuator/prometheus}:
 * <ul>
 *   <li>{@code rebalance_cleanup_keys_removed_total} — running counter of orphaned keys deleted</li>
 *   <li>{@code rebalance_cleanup_key_movement_ratio} — gauge: keys_removed / total_keys_before_sweep
 *       for the most recent sweep. AC requires this stays {@code <= 0.10} (10%).</li>
 * </ul>
 *
 * <p>Pattern mirrors {@code RebalanceMetrics} in rebalance-service.
 */
@Component
public class CleanupMetrics {

    private final Counter keysRemovedTotal;
    private final AtomicReference<Double> lastMovementRatio = new AtomicReference<>(0.0);

    public CleanupMetrics(MeterRegistry registry) {
        this.keysRemovedTotal = Counter.builder("rebalance.cleanup.keys.removed")
                .description("Total orphaned keys removed by the post-rebalance cleanup sweeps")
                .register(registry);

        Gauge.builder("rebalance.cleanup.key.movement.ratio", lastMovementRatio, AtomicReference::get)
                .description("Fraction of total keys removed in the last cleanup sweep (0.0–1.0). "
                        + "AC: must stay <= 0.10")
                .register(registry);
    }

    /** Called once per sweep with the number of keys removed and the store size before removal. */
    public void recordSweep(int keysRemoved, int totalBefore) {
        keysRemovedTotal.increment(keysRemoved);
        double ratio = totalBefore > 0 ? (double) keysRemoved / totalBefore : 0.0;
        lastMovementRatio.set(ratio);
    }

    // --- visible for testing ---

    public double getKeysRemovedCount() {
        return keysRemovedTotal.count();
    }

    public double getLastMovementRatio() {
        return lastMovementRatio.get();
    }
}
