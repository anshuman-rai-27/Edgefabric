package com.epam.edgefabric.cache_node_service.util;

public final class HashRangeUtils {

    private HashRangeUtils() {}

    /**
     * Returns true when {@code hash} falls within {@code [rangeStart, rangeEnd)},
     * handling ring wrap-around when {@code rangeStart > rangeEnd}.
     */
    public static boolean isInRange(long hash, long rangeStart, long rangeEnd) {
        if (rangeStart <= rangeEnd) {
            return hash >= rangeStart && hash < rangeEnd;
        }
        // Wrap-around: range crosses the 0 point on the ring
        return hash >= rangeStart || hash < rangeEnd;
    }
}
