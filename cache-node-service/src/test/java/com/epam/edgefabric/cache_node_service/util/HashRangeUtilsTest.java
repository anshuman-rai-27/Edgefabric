package com.epam.edgefabric.cache_node_service.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("HashRangeUtils")
class HashRangeUtilsTest {

    @Nested
    @DisplayName("Normal range (rangeStart <= rangeEnd)")
    class NormalRange {

        @Test
        @DisplayName("Hash at rangeStart is included (inclusive)")
        void hashAtStartIsIncluded() {
            assertThat(HashRangeUtils.isInRange(100, 100, 200)).isTrue();
        }

        @Test
        @DisplayName("Hash one before rangeEnd is included (exclusive end)")
        void hashBeforeEndIsIncluded() {
            assertThat(HashRangeUtils.isInRange(199, 100, 200)).isTrue();
        }

        @Test
        @DisplayName("Hash at rangeEnd is excluded")
        void hashAtEndIsExcluded() {
            assertThat(HashRangeUtils.isInRange(200, 100, 200)).isFalse();
        }

        @Test
        @DisplayName("Hash below rangeStart is excluded")
        void hashBelowStartIsExcluded() {
            assertThat(HashRangeUtils.isInRange(99, 100, 200)).isFalse();
        }

        @Test
        @DisplayName("Hash above rangeEnd is excluded")
        void hashAboveEndIsExcluded() {
            assertThat(HashRangeUtils.isInRange(300, 100, 200)).isFalse();
        }

        @Test
        @DisplayName("Hash inside range is included")
        void hashInsideRangeIsIncluded() {
            assertThat(HashRangeUtils.isInRange(150, 100, 200)).isTrue();
        }
    }

    @Nested
    @DisplayName("Wrap-around range (rangeStart > rangeEnd)")
    class WrapAroundRange {

        @Test
        @DisplayName("Hash on the high side (>= rangeStart) is included")
        void hashOnHighSideIsIncluded() {
            assertThat(HashRangeUtils.isInRange(900, 800, 50)).isTrue();
        }

        @Test
        @DisplayName("Hash at rangeStart is included")
        void hashAtRangeStartIsIncluded() {
            assertThat(HashRangeUtils.isInRange(800, 800, 50)).isTrue();
        }

        @Test
        @DisplayName("Hash on the low side (< rangeEnd) is included")
        void hashOnLowSideIsIncluded() {
            assertThat(HashRangeUtils.isInRange(10, 800, 50)).isTrue();
        }

        @Test
        @DisplayName("Hash at rangeEnd is excluded")
        void hashAtRangeEndIsExcluded() {
            assertThat(HashRangeUtils.isInRange(50, 800, 50)).isFalse();
        }

        @Test
        @DisplayName("Hash in the middle gap is excluded")
        void hashInMiddleGapIsExcluded() {
            assertThat(HashRangeUtils.isInRange(500, 800, 50)).isFalse();
        }
    }
}
