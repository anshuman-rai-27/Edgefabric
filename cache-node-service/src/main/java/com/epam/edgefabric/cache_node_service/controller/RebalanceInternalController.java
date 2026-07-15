package com.epam.edgefabric.cache_node_service.controller;

import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.model.KeyPageResponse;
import com.epam.edgefabric.cache_node_service.model.PushRangeRequest;
import com.epam.edgefabric.cache_node_service.model.PushRangeStatusResponse;
import com.epam.edgefabric.cache_node_service.service.CacheService;
import com.epam.edgefabric.cache_node_service.service.PushRangeService;
import com.epam.edgefabric.cache_node_service.service.RebalanceCleanupService;
import com.epam.edgefabric.cache_node_service.util.HashRangeUtils;
import com.epam.edgefabric.hashing.Hashing;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * Internal endpoints for rebalancing data migration.
 *
 * <p>These endpoints are called by the rebalance service's {@code MigrationExecutor}
 * during the rebalancing process. They are NOT part of the public cache API.
 *
 * <p>Protocol (from design doc Section 2.2):
 * <ul>
 *   <li>{@code GET /internal/rebalance/keys} — enumerate keys in a hash range</li>
 *   <li>{@code POST /internal/rebalance/data} — fetch entry data for specific keys</li>
 *   <li>{@code POST /internal/rebalance/ack} — acknowledge range migration completion, schedules deferred cleanup</li>
 * </ul>
 */
@RestController
@RequestMapping("/internal/rebalance")
@RequiredArgsConstructor
@Slf4j
public class RebalanceInternalController {

    private final CacheService cacheService;
    private final Hashing hashing;
    private final RebalanceCleanupService cleanupService;
    private final PushRangeService pushRangeService;

    /**
     * Returns a page of keys stored on this node whose hash falls within [rangeStart, rangeEnd).
     * Use {@code offset} + {@code limit} to paginate through large ranges without blowing up memory.
     *
     * @param rangeStart Start of hash range (inclusive)
     * @param rangeEnd   End of hash range (exclusive)
     * @param offset     Number of matching keys to skip (default 0)
     * @param limit      Max keys to return per page (default 1000, capped at 5000)
     */
    @GetMapping("/keys")
    public ResponseEntity<KeyPageResponse> getKeysInRange(
            @RequestParam long rangeStart,
            @RequestParam long rangeEnd,
            @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "1000") int limit) {

        int effectiveLimit = Math.min(limit, 5000);

        Map<String, CacheEntry> store = cacheService.getStore();
        List<String> keysInRange = new ArrayList<>();

        for (String key : store.keySet()) {
            long keyHash = Integer.toUnsignedLong(hashing.hash(key));
            if (HashRangeUtils.isInRange(keyHash, rangeStart, rangeEnd)) {
                keysInRange.add(key);
            }
        }

        keysInRange.sort(Comparator.comparingLong(k -> Integer.toUnsignedLong(hashing.hash(k))));

        int total = keysInRange.size();
        int fromIndex = Math.min(offset, total);
        int toIndex = Math.min(fromIndex + effectiveLimit, total);
        List<String> page = keysInRange.subList(fromIndex, toIndex);
        int nextOffset = fromIndex + page.size();
        boolean hasMore = nextOffset < total;

        log.info("Rebalance key enumeration: range [{}, {}), offset={}, limit={}, returning {}/{} keys",
                rangeStart, rangeEnd, offset, effectiveLimit, page.size(), total);

        return ResponseEntity.ok(new KeyPageResponse(new ArrayList<>(page), nextOffset, hasMore));
    }

    /**
     * Fetches full entry data for the requested keys.
     * Returns a map of key → entry metadata (value as Base64, version, contentType, ttl).
     *
     * @param keys List of keys to fetch
     * @return Map of key → entry data
     */
    @PostMapping("/data")
    public ResponseEntity<Map<String, Map<String, Object>>> getDataForKeys(
            @RequestBody List<String> keys) {

        Map<String, CacheEntry> store = cacheService.getStore();
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();

        for (String key : keys) {
            CacheEntry entry = store.get(key);
            if (entry != null) {
                Map<String, Object> entryData = new LinkedHashMap<>();
                entryData.put("value", Base64.getEncoder().encodeToString(
                        entry.getValue() != null ? entry.getValue() : new byte[0]));
                entryData.put("contentType", entry.getContentType());
                entryData.put("version", entry.getVersion());
                entryData.put("ttl", entry.getTtl());
                result.put(key, entryData);
            }
        }

        log.info("Rebalance data fetch: requested {} keys, returned {} entries",
                keys.size(), result.size());

        return ResponseEntity.ok(result);
    }

    /**
     * Acknowledges that migration is complete for a hash range.
     * Schedules the range for deferred cleanup after a configurable delay
     * ({@code rebalance.cleanup-delay-seconds}, default 300s) to ensure
     * migration fully succeeded before removing orphaned keys.
     *
     * @param rangeStart Start of hash range
     * @param rangeEnd   End of hash range
     */
    @PostMapping("/ack")
    public ResponseEntity<Map<String, String>> acknowledgeRange(
            @RequestParam long rangeStart,
            @RequestParam long rangeEnd) {

        log.info("Rebalance ack received for range [{}, {}). Scheduling deferred cleanup.",
                rangeStart, rangeEnd);

        cleanupService.scheduleCleanup(rangeStart, rangeEnd);

        return ResponseEntity.ok(Map.of(
                "status", "acknowledged",
                "rangeStart", String.valueOf(rangeStart),
                "rangeEnd", String.valueOf(rangeEnd)));
    }

    /**
     * Coordinator-only rebalancing: instructs this node to push all keys in the
     * given hash range directly to the target node. Returns immediately with a taskId.
     * Poll {@code GET /internal/rebalance/push-status/{taskId}} for completion.
     *
     * @param request target host/port and hash range to migrate
     * @return 202 Accepted with taskId for status polling
     */
    @PostMapping("/push-range")
    public ResponseEntity<Map<String, String>> pushRange(@RequestBody PushRangeRequest request) {
        log.info("Push-range request received: target={}:{} range=[{},{})",
                request.targetHost(), request.targetPort(), request.rangeStart(), request.rangeEnd());
        String taskId = pushRangeService.submitPushRange(request);
        return ResponseEntity.accepted().body(Map.of("taskId", taskId));
    }

    /**
     * Returns the current status of a previously submitted push-range task.
     *
     * @param taskId task identifier returned by POST /push-range
     * @return 200 with status, or 404 if task is unknown
     */
    @GetMapping("/push-status/{taskId}")
    public ResponseEntity<PushRangeStatusResponse> pushStatus(@PathVariable String taskId) {
        PushRangeStatusResponse status = pushRangeService.getStatus(taskId);
        if (status == null) {
            log.warn("Push-status requested for unknown taskId={}", taskId);
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(status);
    }

}

