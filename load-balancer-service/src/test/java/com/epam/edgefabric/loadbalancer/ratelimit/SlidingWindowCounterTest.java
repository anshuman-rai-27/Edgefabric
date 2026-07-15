package com.epam.edgefabric.loadbalancer.ratelimit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SlidingWindowCounterTest {

    private SlidingWindowCounter counter;

    @BeforeEach
    void setUp() {
        counter = new SlidingWindowCounter(60_000L); // 1 minute window
    }

    @Test
    @DisplayName("Should start with zero count")
    void shouldStartWithZeroCount() {
        assertThat(counter.getWeightedCount()).isEqualTo(0.0);
        assertThat(counter.getCurrentCount()).isZero();
        assertThat(counter.getPreviousCount()).isZero();
    }

    @Test
    @DisplayName("Should increment current count")
    void shouldIncrementCurrentCount() {
        counter.increment();
        counter.increment();
        counter.increment();

        assertThat(counter.getCurrentCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("Should return weighted count including current window")
    void shouldReturnWeightedCount() {
        for (int i = 0; i < 50; i++) {
            counter.increment();
        }

        double weighted = counter.getWeightedCount();
        // At the start of the window, weighted = current + prev * (1 - elapsed)
        // prev = 0, so weighted should be 50
        assertThat(weighted).isEqualTo(50.0);
    }

    @Test
    @DisplayName("Should reset counters")
    void shouldResetCounters() {
        counter.increment();
        counter.increment();
        counter.reset();

        assertThat(counter.getCurrentCount()).isZero();
        assertThat(counter.getPreviousCount()).isZero();
    }

    @Test
    @DisplayName("Should handle 1-second window for global counter")
    void shouldHandle1SecondWindow() {
        SlidingWindowCounter globalCounter = new SlidingWindowCounter(1_000L);
        for (int i = 0; i < 100; i++) {
            globalCounter.increment();
        }

        assertThat(globalCounter.getCurrentCount()).isEqualTo(100);
    }
}

