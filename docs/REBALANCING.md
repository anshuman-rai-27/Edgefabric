# EdgeFabric Atlas — Rebalancing System: Deep Dive

---

## Table of Contents

1. [Overview](#1-overview)
2. [Architecture](#2-architecture)
3. [End-to-End Flow](#3-end-to-end-flow)
4. [Features Implemented](#4-features-implemented)
5. [Failure Handling](#5-failure-handling)
6. [Missing / Future Improvements](#6-missing--future-improvements)
7. [Design Decisions](#7-design-decisions)
8. [Trade-offs](#8-trade-offs)
9. [Simple Example Walkthrough](#9-simple-example-walkthrough)
10. [Summary](#10-summary)

---

## 1. Overview

### What is Rebalancing?

A distributed cache spreads data across multiple nodes using **consistent hashing** — each node owns a slice of the hash ring. When the topology of that ring changes (a node joins, leaves, or crashes), the ownership of certain hash ranges shifts. Data that was on one node now belongs to another.

**Rebalancing** is the process of physically moving that data to match the new ownership — so that cache reads and writes land on the correct node after the topology change.

### Why is it Required?

Without rebalancing:
- Cache reads after a topology change hit the wrong node → **cache misses**
- Applications fall back to the database for every missed key → **thundering herd**
- The cache effectively becomes useless until data naturally repopulates

With rebalancing:
- Data follows the new ring ownership before traffic is re-routed
- Cache hit rates remain high through topology changes
- The system degrades gracefully instead of catastrophically

### Real-World Problem Scenarios

**Scenario 1 — E-commerce traffic spike (Black Friday)**
Traffic is 10× normal. The ops team adds 3 new cache nodes to absorb load. Without rebalancing, the new nodes are empty. Every request misses the cache and hits the database → the database melts under load.

**Scenario 2 — Node hardware failure**
Node C crashes at 2 AM. It owned 30% of the hash ring. Without rebalancing, 30% of cache reads miss permanently. With rebalancing, the surviving nodes absorb Node C's data and serve traffic normally.

**Scenario 3 — Rolling deployment**
A cache node is taken down for a software upgrade. Rebalancing migrates its data to siblings before the node is stopped, so the upgrade is invisible to the application layer.

---

## 2. Architecture

### Components Involved

```
┌─────────────────────────────────────────────────────────────┐
│                      Rebalance Service                       │
│                                                              │
│  RebalanceCoordinator  ──►  DefaultRebalanceStrategy        │
│         │                          │                         │
│         │                    ┌─────┴──────┐                  │
│         │              MigrationPlanner  MigrationExecutor  │
│         │                    │                  │            │
│  RingStateTracker     ProgressTracker    ClusterStateService │
│                                                              │
└──────────────────────────────┬──────────────────────────────┘
                                │  HTTP (internal APIs)
           ┌────────────────────┼────────────────────┐
           ▼                    ▼                    ▼
      CacheNode A          CacheNode B          CacheNode C
  /internal/rebalance/*                                       
```

### Component Responsibilities

| Component | Role |
|---|---|
| **RebalanceCoordinator** | Entry point. Listens for topology events (`NodeAdded`, `NodeRemoved`). Debounces rapid changes and triggers the rebalance pipeline. |
| **RingStateTracker** | Captures a snapshot of the ring *before* the topology change and computes what ownership changed by comparing it to the *after* state. |
| **DefaultRebalanceStrategy** | Orchestrates the 3-phase pipeline: PLANNING → MIGRATION → CLEANUP. Owns concurrency control and circuit breaking. |
| **MigrationPlanner** | Translates raw ownership changes (delta) into an ordered, optimized list of `MigrationTask` objects. |
| **MigrationExecutor** | Executes a single migration task: fetches keys page by page from the source node, writes them to the target node in batches, acknowledges completion. |
| **ProgressTracker** | Tracks per-task states (`PENDING`, `IN_PROGRESS`, `COMPLETED`, `FAILED`, `SKIPPED`) and overall migration statistics. |
| **ClusterStateService** | Manages cluster-wide state (`NORMAL`, `REBALANCING`, `DEGRADED`). Provides pause/resume mechanics with a configurable circuit-breaker timeout. |
| **RebalanceMetrics** | Publishes Prometheus counters and gauges: `rebalance_keys_migrated_total`, `rebalance_batch_failures_total`, `rebalance_progress`. |
| **MigrationThrottler** | Rate-limits the migration to avoid saturating node network bandwidth (`maxBandwidthBytes`, `batchDelayMs`). |
| **Cache Nodes** | Expose `/internal/rebalance/*` endpoints for key enumeration, data fetching, and migration acknowledgement. |

### Component Interaction Flow

```
TopologyEvent
     │
     ▼
RebalanceCoordinator  ──── debounce (ScheduledExecutorService) ───►  executeRebalance()
     │
     ▼
RingStateTracker.computeDelta()   ──►  OwnershipDelta
     │
     ▼
MigrationPlanner.createPlan()    ──►  List<MigrationTask>
     │
     ▼
DefaultRebalanceStrategy.executeMigrationPhase()
     │
     ├── [Semaphore: maxConcurrentStreams]
     │
     ▼
MigrationExecutor.execute(task)
     │
     ├── GET /internal/rebalance/keys  (paginated)
     ├── POST /internal/rebalance/data (per batch)
     ├── PUT /cache/{key}              (write to target)
     └── POST /internal/rebalance/ack  (trigger deferred cleanup)
```

---

## 3. End-to-End Flow

This section traces a complete rebalance from the moment a topology change is detected to the moment orphaned keys are cleaned up on the source node. Each step maps directly to a class in the codebase with exact field names, config keys, and HTTP contracts.

### Step 0 — Event Origin: How the Rebalance Service Learns About Topology Changes

Before the rebalance coordinator can act, the system must detect that the cluster topology has changed. This happens through two independent channels:

#### Channel 1: MQTT Real-Time Events (Primary)

```
Cache Node                Service Registry              MQTT Broker            Rebalance Service
    │                           │                           │                        │
    ├── POST /nodes ───────────►│                           │                        │
    │   (self-registration)     ├── PUBLISH node-events ───►│                        │
    │                           │   QoS 1                   ├── DELIVER ────────────►│
    │                           │                           │   {eventType:          │
    │                           │                           │    NODE_ADDED,         │
    │                           │                           │    nodeId, host, port} │
    │                           │                           │                        │
    │                           │                    (or NODE_REMOVED when           │
    │                           │                     SWIM detects failure           │
    │                           │                     and CN deregisters peer)       │
```

The shared `MqttSubscriberService` (from `edgefabric-core`) runs in the rebalance service process. On `ApplicationReadyEvent`, it connects to the MQTT broker (`tcp://mosquitto:1883`) and subscribes to the `node-events` topic with QoS 1 (at-least-once delivery).

When a message arrives, `handleMessage()` deserializes the JSON payload into an `MqttNodeEventPayload`, constructs a `CacheNode(nodeId, host, port)` object, and publishes a Spring `NodeAddedEvent` or `NodeRemovedEvent` via `ApplicationEventPublisher`.

**Reconnection resilience:** If the MQTT connection drops, exponential backoff retries (1s → 2s → 4s → … → 60s cap, max 10 attempts). On successful reconnect, the service triggers a full state sync from the service registry to catch any events missed during the disconnection window.

#### Channel 2: Service Registry Polling (Safety Net)

The `NodeStateSyncService` polls `GET /nodes` on the service registry every 60 seconds (`service.registry.sync.interval-ms=60000`). It compares the polled node list against the local hash ring and publishes `NodeAddedEvent` / `NodeRemovedEvent` for any differences. This catches any MQTT messages lost due to broker restarts, network partitions, or subscriber downtime.

**Why both channels?** MQTT provides sub-second event delivery for normal operations. Polling ensures eventual consistency even if MQTT fails completely. The combination guarantees the rebalance service's view of the cluster converges with reality within 60 seconds in the worst case.

### Step 1 — Event Listener Ordering: Snapshot Before Mutation

When a `NodeAddedEvent` or `NodeRemovedEvent` fires, **two listeners** in the rebalance service handle it, and their execution order is critical:

```
Spring Event Bus
     │
     ├─► HashRingEventListener    (@Order(1))   ← runs FIRST
     │       1. ringStateTracker.captureBeforeSnapshot()   ← snapshot the ring BEFORE change
     │       2. consistentHashRing.addNode(node)           ← mutate the ring
     │
     └─► RebalanceCoordinator     (@Order(10))  ← runs SECOND
             1. Track unavailable node IDs (for NODE_REMOVED)
             2. scheduleRebalance()             ← debounced trigger
```

**Why `@Order(1)` before `@Order(10)`?** The `RingStateTracker` must capture the ring state *before* the ring is mutated. If the coordinator ran first, the snapshot would already reflect the new topology, and `computeDelta()` would see no changes — yielding an empty delta and skipping the rebalance entirely.

**For `NodeRemovedEvent` specifically:**
- `HashRingEventListener` captures the snapshot, then removes the node from the ring
- `RebalanceCoordinator` adds the removed node's ID to `unavailableNodeIds` (an `AtomicReference<Set<String>>`) so the delta computation knows not to select it as a migration source
- `unavailableNodeIds` is cleared back to `Set.of()` on `NodeAddedEvent` (additions don't have unavailable nodes)

### Step 2 — Debounce: Coalescing Rapid Topology Changes

The `RebalanceCoordinator` does not execute a rebalance immediately. Instead, it uses a **debounce pattern** via a single-threaded `ScheduledExecutorService`:

```java
// RebalanceCoordinator.java (simplified)
private final ScheduledExecutorService debounceScheduler =
        Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "rebalance-debounce");
            t.setDaemon(true);   // ← won't prevent JVM shutdown
            return t;
        });
private final AtomicReference<ScheduledFuture<?>> pendingDebounce = new AtomicReference<>();

public synchronized void scheduleRebalance() {
    ScheduledFuture<?> existing = pendingDebounce.get();
    if (existing != null) existing.cancel(false);  // ← cancel previous, don't interrupt
    ScheduledFuture<?> next = debounceScheduler.schedule(
            this::executeRebalance, properties.getDebounceMs(), TimeUnit.MILLISECONDS);
    pendingDebounce.set(next);
}
```

**Timeline for 3 rapid events (debounceMs = 5000):**

```
t=0ms     Event1 (Node B added)  ──► schedule executeRebalance at t+5000ms
t=200ms   Event2 (Node C added)  ──► cancel t+5000ms, schedule at t+5200ms
t=800ms   Event3 (Node D added)  ──► cancel t+5200ms, schedule at t+5800ms
                                           │
t=5800ms                                   └──► executeRebalance() fires ONCE
                                                 (ring already has B, C, and D)
```

**Why debounce?** Auto-scaling events often arrive in bursts (e.g., Kubernetes HPA adding 3 pods simultaneously). Running 3 sequential rebalances would each compute a different delta, transfer overlapping key ranges, and waste bandwidth. A single rebalance after the burst sees the final topology and computes the minimal delta.

**Mutex protection:** `executeRebalance()` is guarded by `rebalanceInProgress.compareAndSet(false, true)`. If a debounced event fires while a rebalance is already running, it logs "Rebalance already in progress — skipping" and returns. When the running rebalance completes and resets the flag, any subsequent debounced event will trigger a fresh rebalance for the latest ring state.

### Step 3 — Ownership Delta Computation

The `DefaultRingStateTracker` computes exactly which hash ranges changed ownership. This is the most algorithmically complex step.

#### 3a — Snapshot Mechanics

The tracker holds two `NavigableMap<Long, CacheNode>` snapshots:
- **beforeSnapshot:** Captured by `captureBeforeSnapshot()` before the ring was mutated (called by `HashRingEventListener @Order(1)`)
- **afterSnapshot:** Taken live from `ring.getRingSnapshot()` when `computeDelta()` is called (after mutation)

Both snapshots are `TreeMap` copies — the ring's internal state is never exposed or modified by the tracker.

**Thread safety:** A `ReentrantReadWriteLock` protects the `beforeSnapshot` field. `captureBeforeSnapshot()` takes the write lock; `computeDelta()` takes the read lock. This allows multiple concurrent delta computations (unlikely, but safe) while preventing a snapshot capture from racing with a computation.

#### 3b — Delta Algorithm

```java
// DefaultRingStateTracker.computeOwnershipDelta() — simplified
for each vnode position P in the NEW ring:
    previousPos = (P is first?) ? last vnode position : previous vnode position
    newOwners = getOwnersFromSnapshot(newRing, P, replicationFactor=3)
    oldOwners = getOwnersFromSnapshot(oldRing, P, replicationFactor=3)

    for each node in newOwners:
        if node was NOT in oldOwners:
            source = findBestSource(oldOwners, newOwners, unavailableNodeIds)
            if source exists:
                emit RangeOwnershipChange(previousPos → P, gainingNode=node, losingNode=source)
```

**`getOwnersFromSnapshot(ring, hashPos, count)`:** Walks clockwise from `hashPos` on the ring, collecting up to `count` distinct physical nodes (skipping duplicate vnode entries for the same node). Uses `NavigableMap.tailMap()` for efficient lookup, and wraps around to the beginning of the ring if fewer than `count` owners are found in the tail.

**`findBestSource(oldOwners, newOwnerIds, unavailableNodeIds)`:** Selects the best node to pull data from:
1. **First preference:** An old owner that is NOT in the new owner set AND is NOT unavailable (i.e., the node that is truly "losing" this range — it has the data and won't need it anymore)
2. **Fallback:** Any old owner that is NOT unavailable (even if it's also a new owner — at least it has the data)
3. If all old owners are unavailable → returns `null` → this range change is **skipped** (no source to pull from)

**Example with RF=3 and Node D added to a 3-node cluster (A, B, C):**

```
Before:   vnode at hash 42000 → owners [A, B, C]
After:    vnode at hash 42000 → owners [D, A, B]   (D is closest clockwise)

New owner D was not in old owners → need migration
Best source: C (was an old owner, is NOT a new owner and NOT unavailable)
Emit: RangeOwnershipChange(prevPos → 42000, gaining=D, losing=C)
```

**Edge case — RF ≥ number of nodes:** With RF=3 and only 3 nodes, every position is owned by all 3 nodes. Adding or removing a node might produce zero changes because the remaining/new nodes already own everything. This is why the system correctly reports "0 range changes" when testing with 3 nodes and RF=3.

#### 3c — Result Structure

```java
public record RangeOwnershipChange(long rangeStart, long rangeEnd,
                                    CacheNode gainingNode, CacheNode losingNode) {}

public record OwnershipDelta(List<RangeOwnershipChange> changes) {
    public boolean isEmpty() { return changes.isEmpty(); }
    public int size() { return changes.size(); }
}
```

If the delta is empty (no changes), `DefaultRebalanceStrategy.execute()` logs "No ownership changes detected — skipping rebalance" and returns immediately without entering the migration pipeline.

### Step 4 — Migration Plan Creation

`DefaultMigrationPlanner.createPlan()` transforms a raw `OwnershipDelta` (potentially hundreds of per-vnode changes) into an optimized, ordered `List<MigrationTask>`.

#### 4a — Grouping by Node Pair

Raw changes are grouped by their `source → target` node pair:

```
GroupKey: "node-A->node-D"  →  [change1(range 100→200), change2(range 300→400), change3(range 200→300)]
GroupKey: "node-C->node-D"  →  [change4(range 500→700), change5(range 800→900)]
```

This ensures all ranges flowing between the same pair of nodes are handled together, enabling range merging.

#### 4b — Range Merging

Within each group, changes are sorted by `rangeStart` and contiguous ranges are merged:

```
Before merge: [100→200, 200→300, 300→400]   (3 changes)
After merge:  [100→400]                       (1 task)

Before merge: [500→700, 800→900]             (2 changes, gap at 700→800)
After merge:  [500→700, 800→900]             (2 tasks, cannot merge)
```

**Why merge?** Each `MigrationTask` involves HTTP round-trips (key fetching, data transfer, ACK). Merging 100 contiguous vnode ranges into 1 task reduces overhead from 100 HTTP conversations to 1. The cache node's key enumeration endpoint handles the full merged range in a single paginated scan.

#### 4c — Sorting: Priority Then Size

```java
tasks.sort(Comparator
    .comparingInt(t -> t.priority().getOrder())         // HIGH (0) before NORMAL (1)
    .thenComparingLong(t -> -(t.rangeEnd() - t.rangeStart())));  // largest range first
```

Largest ranges are front-loaded so that the most data-intensive work starts immediately and runs concurrently with smaller tasks.

#### 4d — MigrationTask Structure

```java
public record MigrationTask(
    String id,           // UUID — unique per task, used as key in ProgressTracker
    CacheNode source,    // node to pull data FROM
    CacheNode target,    // node to push data TO
    long rangeStart,     // inclusive hash range start
    long rangeEnd,       // exclusive hash range end
    MigrationPriority priority  // HIGH or NORMAL
) { }
```

The `id` field is a random UUID generated at plan creation time. It serves as the primary key in `ProgressTracker`'s `ConcurrentHashMap<String, MigrationStatus>` for status tracking.

### Step 5 — Phase 1: PLANNING (State Transition)

```java
// DefaultRebalanceStrategy.execute()
log.info("═══ Rebalance Phase 1: PLANNING ═══");
OwnershipDelta delta = ringStateTracker.computeDelta(context.unavailableNodeIds());
List<MigrationTask> plan = planner.createPlan(delta);

progressTracker.initialize(plan);         // ← registers all tasks as PENDING, resets all counters
clusterStateService.setState(REBALANCING); // ← cluster state: NORMAL → REBALANCING
```

**`progressTracker.initialize(plan)`:** Clears all state from any previous rebalance, sets `startedAt = Instant.now()`, resets atomic counters (total, completed, failed, inProgress, keysTransferred, bytesTransferred) to zero, and registers every task as `MigrationStatus.PENDING` in the status map. Also calls `metrics.resetProgress()` to zero out the Prometheus `rebalance_progress` gauge.

**`clusterStateService.setState(REBALANCING)`:** Transitions from `NORMAL` to `REBALANCING`. This has a side effect: `getAdjustedTimeoutMs()` now returns `baseTimeout × 1.5` — any component that queries timeout values gets relaxed timeouts to tolerate the extra network load from migration.

### Step 6 — Phase 2: MIGRATION (Task Execution)

This is the core of the rebalance — where data physically moves between nodes. The implementation uses a **thread pool + semaphore** pattern for bounded concurrency.

#### 6a — Concurrency Architecture

```java
// DefaultRebalanceStrategy.executeMigrationPhase()
Semaphore concurrencyLimiter = new Semaphore(properties.getMaxConcurrentStreams()); // default 2
List<CompletableFuture<Void>> futures = new ArrayList<>(plan.size());

for (MigrationTask task : plan) {
    // Pre-flight checks before acquiring semaphore...
    concurrencyLimiter.acquire();  // ← blocks if 2 tasks already running

    CompletableFuture<Void> future = CompletableFuture.runAsync(
        () -> executeMigrationTask(task), migrationExecutor
    ).whenComplete((result, ex) -> concurrencyLimiter.release());  // ← always release permit

    futures.add(future);
}

CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join(); // ← wait for ALL tasks
```

**Thread pool:** The `migrationExecutor` is a `ThreadPoolTaskExecutor` configured via `RebalanceProperties`:
- Core pool: 5 threads, max pool: 10 threads, queue capacity: 1000
- Thread name prefix: `rebalance-`
- Priority: `Thread.NORM_PRIORITY - 2` (lower than normal — migration should not starve request handling threads)
- Keep-alive: 60 seconds for idle threads beyond core

**Pre-flight checks** before each task submission:
1. **Cancellation check:** `if (context.isCancelled().get())` — operator called `POST /internal/rebalance/cancel`, skip remaining tasks
2. **Circuit breaker check:** `if (progressTracker.shouldCircuitBreak())` — `failedTasks / totalTasks > 0.20`, pause migration and wait for operator intervention or timeout

#### 6b — Circuit Breaker Detail

```
                          ┌────── failedTasks > 20% of totalTasks ──────┐
                          │                                              │
                          ▼                                              │
      clusterStateService.pause()                                        │
              │                                                          │
              ▼                                                          │
      awaitResumeIfPaused(circuitBreakerTimeoutMs = 600_000)             │
              │                                                          │
              ├─── resumed=true (operator called POST /resume) ──► continue to next task
              │
              └─── resumed=false (10 min timeout elapsed) ──► log error, setState(NORMAL), return
                                                               (migration auto-cancelled)
```

The operator can observe the paused state via `GET /internal/rebalance/status` and investigate. Options:
- `POST /internal/rebalance/resume` — unblocks the condition variable, migration continues
- `POST /internal/rebalance/cancel` — sets the `cancelled` flag, remaining tasks are skipped on next loop iteration

#### 6c — Single Task Execution (with Task-Level Retry)

```java
// DefaultRebalanceStrategy.executeMigrationTask()
progressTracker.markInProgress(task);  // ← PENDING → IN_PROGRESS

for (int attempt = 1; attempt <= maxAttempts; attempt++) {  // maxAttempts = 5
    try {
        executor.execute(task, throttler);   // ← the actual migration work
        progressTracker.markCompleted(task);  // ← IN_PROGRESS → COMPLETED
        return;
    } catch (MigrationException e) {
        log.warn("Migration task failed (attempt {}/{}): {}", attempt, maxAttempts, task);
        if (attempt < maxAttempts) {
            long backoff = retryBaseBackoffMs * (1L << (attempt - 1));
            // attempt 1: 1s, attempt 2: 2s, attempt 3: 4s, attempt 4: 8s
            Thread.sleep(backoff);
        }
    }
}
progressTracker.markFailed(task);  // ← IN_PROGRESS → FAILED (after all 5 attempts exhausted)
```

**State transitions per task:**
```
PENDING ──► IN_PROGRESS ──► COMPLETED   (happy path)
                          └► FAILED      (after 5 attempts)
```

#### 6d — Inside `DefaultMigrationExecutor.execute()`: The Migration Work

This is where the three cache-node HTTP endpoints are called in sequence.

**Phase A — Paginated Key Fetching:**

```
┌─────────────────────────────────────────────────────────────┐
│  Rebalance Service (MigrationExecutor)                      │
│                                                              │
│  pageOffset = 0                                              │
│  while (true):                                               │
│    page = fetchRebalanceKeys(source, rangeStart, rangeEnd,  │
│                               pageOffset, keyPageSize=1000)  │
│    if (firstPage && page.keys is empty) → skip task          │
│    migrate keys in batches...                                │
│    if (!page.hasMore) break                                  │
│    pageOffset = page.nextOffset                              │
└─────────────────────────────────────────────────────────────┘
         │
         │  GET /internal/rebalance/keys?rangeStart=X&rangeEnd=Y&offset=0&limit=1000
         ▼
┌─────────────────────────────────────────────────────────────┐
│  Cache Node (RebalanceInternalController)                    │
│                                                              │
│  1. effectiveLimit = min(limit, 5000)      ← hard cap       │
│  2. Iterate ALL keys in CacheService.getStore()              │
│  3. For each key: hash = MurmurHash3(key) as unsigned long   │
│  4. If HashRangeUtils.isInRange(hash, rangeStart, rangeEnd)  │
│     → add to keysInRange list                                │
│  5. Sort keysInRange by hash (ascending)   ← stable pagination│
│  6. Slice: fromIndex=min(offset, total)                      │
│            toIndex=min(fromIndex+limit, total)               │
│  7. Return KeyPageResponse {                                 │
│       keys=[...page...],                                     │
│       nextOffset=fromIndex+page.size(),                      │
│       hasMore=(nextOffset < total)                           │
│     }                                                        │
└─────────────────────────────────────────────────────────────┘
```

**Ring wrap-around handling** on the cache node side:

```java
// HashRangeUtils.isInRange()
if (rangeStart <= rangeEnd) {
    return hash >= rangeStart && hash < rangeEnd;   // normal range
}
return hash >= rangeStart || hash < rangeEnd;       // wraps around 0
```

A range like `[4000000000, 500000000)` (crossing the uint32 boundary) would match hashes `≥ 4000000000` OR `< 500000000`.

**Why sort by hash?** Sorting creates a deterministic key ordering across pages. If 5000 keys match the range, page 1 returns keys with the 1000 lowest hashes, page 2 returns the next 1000, etc. This ensures no key is missed or duplicated across pages, as long as the store doesn't change mid-pagination (it can — see trade-offs in Section 8).

**Phase B — Batch Data Transfer:**

For each page of keys, the executor breaks them into batches of `batchSize` (default 100):

```
Page keys:  [k1, k2, k3, ... k250]
                │
                ├── Batch 1: [k1..k100]
                ├── Batch 2: [k101..k200]
                └── Batch 3: [k201..k250]
```

Each batch goes through `transferBatchWithRetry()` → `transferBatch()`:

```
Step 1:  POST /internal/rebalance/data    (body: ["k1","k2",...,"k100"])
                │
                ▼
         Cache Node looks up each key in its store, returns:
         {
           "k1": { "value": "<base64>", "contentType": "text/plain", "version": 17, "ttl": 3600 },
           "k2": { "value": "<base64>", "contentType": "application/json", "version": 5, "ttl": null },
           ...
         }
                │
                ▼
Step 2:  For each entry in the response:
         Build a StoredValue { data, contentType, version, ttl }
         PUT http://targetNode:8082/cache/{key}
             Headers:
               Content-Type: text/plain (or whatever the original contentType was)
               X-Cache-Version: 17
               X-Cache-Expires: 3600 (if TTL present)
             Body: raw byte[] data
                │
                ▼
Step 3:  Record metrics:
         progressTracker.recordBatchTransfer(entryCount, totalBytes)
         metrics.recordKeysMigrated(successCount)
```

**Data format:** Values are encoded as Base64 strings in the `/data` response because the cache stores raw `byte[]` and JSON cannot represent binary data directly. The rebalance service decodes Base64 back to `byte[]` before writing to the target.

**Version preservation:** The original `version` timestamp is included in the PUT request header. This ensures the target node receives the entry with its correct version, so quorum reads and conflict resolution continue to work correctly after migration.

**TTL preservation:** If the original entry had a TTL, it's forwarded via the `X-Cache-Expires` header. The target node starts the TTL countdown from the current time — meaning migrated entries get a fresh TTL window. This is intentional: the alternative (computing remaining TTL) would require clock synchronization across nodes.

**Batch-level retry with jitter:**

```java
for (int attempt = 1; attempt <= 3; attempt++) {    // retryMaxBatchAttempts = 3
    try {
        transferBatch(source, target, batchKeys);
        throttler.waitIfNeeded();                   // ← bandwidth enforcement
        return;                                     // success
    } catch (Exception e) {
        if (attempt == 3) {
            metrics.recordBatchFailure();           // ← Prometheus counter increment
            throw new MigrationException("Batch transfer failed", e);
        }
        long backoff = baseBackoffMs * (1L << (attempt - 1))   // 1s, 2s
                     + random.nextLong(baseBackoffMs / 2 + 1);  // +0..500ms jitter
        Thread.sleep(backoff);
    }
}
```

**Jitter purpose:** If 2 concurrent migrate streams both fail on the same target node (e.g., it's briefly overloaded), jitter ensures they don't retry at the exact same millisecond, which would cause another collision. The `SecureRandom` provides cryptographically random jitter values.

**Combined worst case:** A single batch of 100 keys can be attempted up to `3 batch retries × 5 task retries = 15 times` before being permanently failed. With exponential backoff at both levels, the total wall-clock time before permanent failure can reach ~2.5 minutes per batch.

**Phase C — Migration Acknowledgement:**

After ALL pages have been successfully transferred for a task:

```
POST /internal/rebalance/ack?rangeStart=X&rangeEnd=Y
         │
         ▼
Cache Node (RebalanceInternalController):
    cleanupService.scheduleCleanup(rangeStart, rangeEnd)

    Returns: { "status": "acknowledged",
               "rangeStart": "X",
               "rangeEnd": "Y" }
```

**Important:** The ACK is only sent after the **entire** task completes — all pages, all batches. If any batch fails permanently (after all 3 retry attempts) and propagates a `MigrationException`, the task-level retry kicks in. If the task itself fails permanently (after all 5 attempts), the ACK is **never sent** — the source node never schedules cleanup for that range, preserving the data.

#### 6e — Throttling Between Batches

After each successful batch, `throttler.waitIfNeeded()` enforces the configured bandwidth limit:

```
Configuration:
  rebalance.max-bandwidth-bytes=52428800     (50 MB/s)
  rebalance.batch-delay-ms=10               (minimum 10ms pause between batches)

Behavior:
  After each batch: sleep(max(batchDelayMs, calculatedDelay))
  where calculatedDelay is based on bytes transferred vs. maxBandwidthBytes per second
```

The delay is adjustable at runtime via `PUT /internal/rebalance/throttle?delayMs=N` — an operator can increase the delay if they observe latency degradation on cache reads during migration.

### Step 7 — Phase 3: CLEANUP (Rebalance Service Side)

After all migration tasks complete (or fail), the rebalance service performs its own cleanup:

```java
// DefaultRebalanceStrategy.execute()
log.info("═══ Rebalance Phase 3: CLEANUP ═══");
ringStateTracker.clearSnapshot();              // ← null out beforeSnapshot (free memory)
throttler.reset();                             // ← reset bandwidth accounting
clusterStateService.setState(ClusterState.NORMAL);  // ← REBALANCING → NORMAL

RebalanceStatus status = progressTracker.buildStatus(
        clusterStateService.getState(), throttler.getCurrentDelayMs());
log.info("═══ Rebalance COMPLETED: {} tasks done, {} failed, {} keys transferred, {} bytes ═══",
        status.completedTasks(), status.failedTasks(),
        status.keysTransferred(), status.bytesTransferred());
```

**`ringStateTracker.clearSnapshot()`:** Sets `beforeSnapshot = null` under the write lock. This frees the `TreeMap` for GC and ensures a subsequent `computeDelta()` returns an empty delta (preventing stale state from causing phantom rebalances).

**`throttler.reset()`:** Resets internal bandwidth accounting to zero. The next rebalance starts with a clean bandwidth window.

**`clusterStateService.setState(NORMAL)`:** Transitions back to `NORMAL`. All adjusted timeouts return to their base values.

**Status snapshot:** The final `RebalanceStatus` is built from `ProgressTracker` state and includes:

| Field | Type | Description |
|---|---|---|
| `clusterState` | `ClusterState` | `NORMAL` (post-cleanup) |
| `totalTasks` | `int` | Total tasks in the plan |
| `completedTasks` | `int` | Tasks that finished successfully |
| `failedTasks` | `int` | Tasks that exhausted all retries |
| `pendingTasks` | `int` | `total - completed - failed - inProgress` |
| `inProgressTasks` | `int` | Tasks currently executing (0 at this point) |
| `progress` | `double` | `completedTasks / totalTasks` (0.0 → 1.0) |
| `keysTransferred` | `long` | Total keys written to target nodes |
| `bytesTransferred` | `long` | Total bytes transferred |
| `estimatedSecondsRemaining` | `long` | `0` at this point |
| `startedAt` | `Instant` | When `initialize()` was called |
| `currentThrottleDelayMs` | `long` | Throttle delay at completion time |

This status is queryable at any time via `GET /internal/rebalance/status`.

### Step 8 — Deferred Cleanup on Cache Nodes

This step runs entirely on the **source cache node**, asynchronously after the rebalance service has finished.

#### 8a — Scheduling

When `POST /internal/rebalance/ack?rangeStart=X&rangeEnd=Y` is received:

```java
// RebalanceCleanupService.scheduleCleanup()
Instant eligibleAt = Instant.now().plusSeconds(cleanupDelaySeconds);  // default 300s = 5 min
pendingCleanups.add(new AckedRange(rangeStart, rangeEnd, eligibleAt));
```

The `pendingCleanups` queue is a `ConcurrentLinkedQueue<AckedRange>` — lock-free, thread-safe, unbounded. Multiple ACKs from different migration tasks can be queued concurrently without contention.

#### 8b — Periodic Sweep

A `@Scheduled` method runs every 60 seconds (`rebalance.cleanup-sweep-interval-ms=60000`):

```java
@Scheduled(fixedRateString = "${rebalance.cleanup-sweep-interval-ms:60000}")
public void sweep() {
    // 1. Peek at the queue head; drain all ranges past their eligibleAt
    Instant now = Instant.now();
    List<AckedRange> eligible = new ArrayList<>();
    while (head = pendingCleanups.peek() != null && !now.isBefore(head.eligibleAt)) {
        eligible.add(pendingCleanups.poll());
    }

    // 2. Single-pass cleanup across all eligible ranges
    int totalRemoved = cleanupRanges(eligible);
}
```

**Why single-pass?** `cleanupRanges()` iterates the store once, checking each key against ALL eligible ranges. This is O(N × R) where N is store size and R is number of eligible ranges — but it avoids R separate full-store scans, which would be O(N × R) anyway but with R times worse cache locality.

#### 8c — Key Deletion

```java
private int cleanupRanges(List<AckedRange> ranges) {
    Map<String, CacheEntry> snapshot = cacheStore.getAll();
    int totalBefore = snapshot.size();

    List<String> keysToRemove = snapshot.keySet().stream()
        .filter(key -> {
            long keyHash = Integer.toUnsignedLong(hashing.hash(key));
            return ranges.stream()
                .anyMatch(r -> HashRangeUtils.isInRange(keyHash, r.rangeStart, r.rangeEnd));
        })
        .toList();

    keysToRemove.forEach(cacheStore::remove);
    cleanupMetrics.recordSweep(keysToRemove.size(), totalBefore);
}
```

After cleanup, the log reports a **key-movement ratio** (e.g., "15/95 keys removed (15.8%)") and records it as a Prometheus metric (`rebalance_cleanup_key_movement_ratio`).

#### 8d — Safety Properties

| Property | Guarantee |
|---|---|
| **No premature deletion** | Cleanup waits `cleanupDelaySeconds` (default 5 min) after ACK |
| **No deletion without ACK** | If migration fails, ACK is never sent → cleanup never scheduled |
| **Crash resilience** | If the cache node restarts, `pendingCleanups` (in-memory queue) is lost. Orphaned keys survive until TTL/LRU eviction naturally reclaims them |
| **First-sweep warning** | On first sweep after startup, if the queue is empty, a WARN log distinguishes "no rebalance occurred" from "state lost on crash" |
| **Idempotency** | If the same range is ACKed twice (retry), two cleanup entries are queued. The second sweep finds no matching keys (already deleted) and removes 0 — harmless |

### Step 9 — (Future) Verification Phase

A VERIFICATION phase is planned between migration and cleanup. It would insert between Step 6 (migration complete) and Step 7 (cleanup):

```
Phase 2: MIGRATION ──► Phase 2.5: VERIFICATION ──► Phase 3: CLEANUP
```

**Planned verification strategy:**
1. **Count verification:** For each migrated range, query the target node's `/internal/rebalance/keys` endpoint with the same `rangeStart/rangeEnd` and compare the returned key count against the count transferred
2. **Spot-check sampling:** Randomly sample 5–10% of migrated keys, fetch their values from the target, and compare checksums (SHA-256 of `byte[]` data) against the source
3. **Blocking gate:** If verification fails (count mismatch or checksum mismatch), mark the task as `FAILED` and do NOT send the ACK — preventing cleanup of the source data

**Why it matters:** The current system trusts that HTTP 2xx from the target node means the data was correctly persisted. But silent failures (partial writes, serialization bugs, storage corruption) would only be discovered after the source data is deleted during cleanup — making recovery impossible. Verification closes this gap.

Currently not implemented.

---

## 4. Features Implemented

### Range-Based Migration

Data is not moved key-by-key globally. The consistent hash ring is divided into contiguous ranges. Migration works range-by-range — the source node filters its keyspace using hash range bounds. Only keys with `rangeStart ≤ hash(key) < rangeEnd` are moved.

**Ring wrap-around** is handled: a range where `start > end` (crosses the 0 boundary) uses `hash >= start OR hash < end`.

### Pagination for Key Fetching

```
GET /internal/rebalance/keys?rangeStart=X&rangeEnd=Y&offset=0&limit=1000
```

Without pagination, fetching all keys in a large range in one HTTP response could allocate gigabytes of memory. Pagination bounds the response to `limit` keys per page (capped at 5000), with `nextOffset` tracking position across pages.

Keys are sorted by hash for stable, deterministic pagination across multiple requests.

### Batch Processing

Within each page, keys are grouped into batches of `batchSize` (default 100). Each batch is a single `POST /internal/rebalance/data` call followed by individual `PUT /cache/{key}` writes. Batching reduces round-trip overhead vs. one HTTP call per key.

### Retry Mechanism (Two Levels)

- **Batch retries:** If a batch transfer fails (network timeout, 5xx), retry up to 3 times before failing the batch.
- **Task retries:** If the executor throws `MigrationException` for a task, retry the entire task up to 5 times before marking it `FAILED`.

### Exponential Backoff with Jitter

```
backoff = baseBackoffMs × 2^(attempt-1) + random(baseBackoffMs / 2)
```

Jitter prevents all retrying tasks from hitting the target node simultaneously (thundering herd on recovery).

### Concurrency Control

A `Semaphore(maxConcurrentStreams)` limits how many migration tasks run in parallel (default 2). Tasks above the limit queue up, waiting for a permit. This prevents the rebalance from consuming all node bandwidth and threads.

### Throttling

`MigrationThrottler` enforces `maxBandwidthBytes` (default 50 MB/s). After each successful batch, it checks how much data has been transferred in the current window and sleeps (`batchDelayMs`) if the rate is too high. The delay is adjustable at runtime via `PUT /internal/rebalance/throttle?delayMs=N`.

### Circuit Breaker

If more than 20% of tasks fail (`failedTasks / totalTasks > 0.20`), the circuit breaker trips:

1. Migration is **paused** — `ClusterStateService.pause()`
2. All in-flight tasks wait on a condition variable
3. An operator can investigate and call `POST /internal/rebalance/resume` to unblock
4. If no resume arrives within `circuitBreakerTimeoutMs` (default 10 minutes), migration **auto-cancels** to prevent hanging forever

### Progress Tracking

Each task moves through states: `PENDING → IN_PROGRESS → COMPLETED / FAILED / SKIPPED`.

`GET /internal/rebalance/status` returns:
- Total / completed / failed / pending / in-progress task counts
- Keys transferred, bytes transferred
- Progress percentage (0–100%)
- Estimated seconds remaining (computed from migration rate)
- Current throttle delay

### Cluster State Management

| State | Meaning |
|---|---|
| `NORMAL` | No rebalance in progress. Read/write timeouts use base values. |
| `REBALANCING` | Active migration. Timeouts scale ×1.5 to tolerate extra load. |
| `DEGRADED` | Cluster health is poor. Timeouts scale ×2. |

### Prometheus Metrics

| Metric | Type | Meaning |
|---|---|---|
| `rebalance_keys_migrated_total` | Counter | Keys successfully written to target nodes |
| `rebalance_batch_failures_total` | Counter | Batch transfer failures (after all retries) |
| `rebalance_progress` | Gauge | 0.0 → 1.0 migration progress |

### Deferred Cleanup

The source node does not delete migrated keys immediately. After receiving `POST /internal/rebalance/ack`, it schedules cleanup with a `cleanupDelaySeconds` grace period (default 5 minutes). A background sweep runs every minute and removes eligible ranges. Keys that expire via TTL/LRU before cleanup fires are handled naturally.

---

## 5. Failure Handling

### Migration Task Fails

Task-level retries (up to 5 attempts, exponential backoff) fire before the task is marked `FAILED`. Failed tasks do not block other tasks — they run concurrently. After all tasks finish, a summary logs how many failed.

If `> 20%` fail → circuit breaker trips → migration pauses for human intervention.

### Node is Down During Migration

The `RestCacheNodeClient` catches `RestClientException` (network errors, timeouts). The batch or key fetch fails, triggering batch-level retries (3 attempts). If the node is still down after all retries, the batch fails, propagating to task-level retries (5 attempts). If still down, the task is marked `FAILED`.

The source node's data is **not deleted** (cleanup fires only after an explicit ACK). So a partially migrated task leaves data safe on the source until the range is re-attempted in a future rebalance.

### Partial Data Transfer

Scenario: 5 out of 10 batches succeed before the executor fails. The ACK is never sent. The source node **never schedules cleanup** for that range. The partially written data on the target node is orphaned but harmless (it will be overwritten if the task is retried, or expire via TTL).

On the next rebalance trigger, the same task will run again and re-transfer all keys in the range from scratch.

### Rebalance Already In Progress

`rebalanceInProgress.compareAndSet(false, true)` acts as a mutex. If a rebalance is running and a new topology event fires, `scheduleRebalance()` queues a new debounced task. When the running rebalance finishes and resets the flag, the queued task fires and starts a fresh rebalance for the latest topology state.

---

## 6. Missing / Future Improvements

### Verification Phase

Before cleanup, a verification step should:
- Count keys on the target node for each migrated range and compare to source counts
- Spot-check a sample of key values (hash comparison)
- Block cleanup if verification fails

**Why it matters:** Currently, if the write to the target node silently corrupts data (bit flip, serialization bug), cleanup deletes the only good copy on the source.

### Strong Consistency Guarantees

The current system is **eventually consistent** during migration. A read for a key that is mid-migration might:
- Hit the source (still there, correct) ✓
- Hit the target (already written) ✓
- Hit neither if the routing table updated before migration finished ✗

A future improvement: the load balancer should route reads for migrating ranges to the source node until the ACK fires, then switch to the target.

### Streaming Optimizations

Key fetching currently collects all matching keys in a range into a sorted list server-side before paginating. For truly massive nodes (millions of keys), this is still O(N) memory per request. A true streaming solution would need a **sorted hash-based index** on the cache node so the endpoint can seek directly to the offset without full iteration.

### Better Fault Tolerance

- **Persistent migration state:** If the rebalance service crashes mid-migration, all progress is lost. A durable checkpoint (e.g., in Redis or a database) would allow resuming from where it stopped.
- **Idempotent writes:** Target writes should be idempotent (they already are via `PUT /cache/{key}` with version headers) but ACK should also be idempotent to avoid double-cleanup scheduling on retry.

---

## 7. Design Decisions

### Why is Rebalancing a Separate Service?

Running rebalancing inside the load balancer would couple the hot request path with a heavy background operation. The load balancer must respond to cache reads in microseconds — a migration task consuming CPU and network on the same process degrades latency. A separate service can be:
- Scaled independently
- Throttled without affecting request serving
- Deployed, upgraded, or restarted without impacting traffic

### Why Pull-Based Migration?

The rebalance service **pulls** data from the source node rather than pushing it from the source to the target. This means the rebalance service controls the pace and drives the protocol.

Alternatives considered:
- **Push from source:** The source node would need to know about the rebalance plan. It would have to be notified, maintain state, and drive its own migration — coupling business logic into the cache node.
- **Push from target:** The target would need to know which keys it should own, query the source, and write itself — same coupling problem.

Pull from a dedicated service keeps cache nodes dumb data stores with simple APIs, and puts all migration intelligence in one place.

### Why Pagination is Critical

A cache node with 5 million keys in a migrating range would return a 500 MB JSON response to a single `GET /internal/rebalance/keys` call. This would:
- OOM the cache node (building the response list)
- OOM the rebalance service (deserializing it)
- Time out the HTTP connection

Pagination bounds memory usage on both sides to `limit × (key size)` per page — predictable and controllable.

### Why Cleanup is Deferred

Deleting source keys immediately after a write would be catastrophic if:
- The write to the target failed silently
- The migration service crashed between write and delete
- A network partition caused the target write to be lost

Deferred cleanup (5-minute default) gives time for:
- The ACK flow to confirm migration completed
- In-flight reads on the source to complete
- An operator to intervene if something went wrong

The cost is temporary data duplication. The benefit is data safety.

### Why Verification Should Exist

The migration path has multiple failure points (network, serialization, storage). Moving data without verifying it arrived correctly is like copying files without checking the checksums. Verification closes this gap and ensures cleanup only removes data that is confirmed safe on the target.

---

## 8. Trade-offs

### Performance vs. Consistency

| | Performance | Consistency |
|---|---|---|
| **Migration speed** | Increase `maxConcurrentStreams`, `batchSize` | Slower migration = less risk of mid-migration reads hitting wrong state |
| **Deferred cleanup** | Data duplication uses storage | Ensures no data loss if migration fails |
| **No verification** | Faster completion | Risk of silent data corruption |

The current implementation chooses **performance over strong consistency** — migration runs fast but there is a window where data can be read from either the source or target.

### Speed vs. Safety

| Setting | Fast (Aggressive) | Safe (Conservative) |
|---|---|---|
| `maxConcurrentStreams` | High (4–8) | Low (1–2) |
| `circuitBreakerTimeoutMs` | Short (1 min) | Long (10 min) |
| `cleanupDelaySeconds` | Short (60s) | Long (300s+) |
| Retry attempts | Few | Many |

Tuning these is context-dependent. A dev environment can use aggressive settings. Production should use conservative ones.

### Simplicity vs. Robustness

The current design is intentionally simple:
- No persistent checkpointing (if the rebalance service restarts, start over)
- No distributed coordination (only one rebalance runs at a time, enforced by `AtomicBoolean`)
- No streaming (full page of keys per HTTP call)

Future robustness improvements (checkpointing, distributed locking, streaming) would add significant complexity. The current design is a solid foundation that handles the most common failure scenarios correctly.

---

## 9. Simple Example Walkthrough

### Scenario: Node B is Added to a 2-Node Cluster

**Initial state:** 2 nodes, hash ring 0–999.
- Node A owns range [0, 500)
- Node C owns range [500, 1000)

**Action:** Node B is added.

**New ring:** 3 nodes, evenly distributed.
- Node A owns [0, 333)
- Node B owns [333, 666)  ← NEW
- Node C owns [666, 1000)

**Ownership delta computed:**
```
Range [333, 500): was owned by A → now owned by B
Range [500, 666): was owned by C → now owned by B
```

**Migration plan:**
```
Task 1: Move [333, 500) from A → B   (priority: NORMAL)
Task 2: Move [500, 666) from C → B   (priority: NORMAL)
```

**Execution for Task 1 (A → B):**

```
1. GET http://nodeA:8081/internal/rebalance/keys?rangeStart=333&rangeEnd=500&offset=0&limit=1000
   Response: { keys: ["product:123", "user:456", ...42 keys], nextOffset: 42, hasMore: false }

2. Batch 1 (keys 1–42):
   POST http://nodeA:8081/internal/rebalance/data  ← fetch values for all 42 keys
   PUT http://nodeB:8082/cache/product:123         ← write to B
   PUT http://nodeB:8082/cache/user:456            ← write to B
   ... (42 writes total)

3. POST http://nodeA:8081/internal/rebalance/ack?rangeStart=333&rangeEnd=500
   ← Node A schedules deletion of [333, 500) keys after 5 minutes
```

**Same for Task 2 (C → B).**

**After 5 minutes:**
- Node A deletes keys with hash in [333, 500)
- Node C deletes keys with hash in [500, 666)
- Node B has a complete copy of all keys it now owns

**Cluster state returns to NORMAL. Migration complete.**

---

## 10. Summary

### Key Takeaways

1. **Rebalancing keeps cache hit rates high** through topology changes by physically moving data to match new ring ownership.

2. **Consistent hashing minimizes the blast radius** — only the ranges adjacent to changed nodes need to move, not the entire dataset.

3. **The rebalance service is deliberately separate** from cache nodes and the load balancer — it acts as a coordinator that drives migration without adding complexity to the hot path.

4. **Pull-based migration** keeps cache nodes simple. They expose three dumb APIs: list keys in a range, return data for keys, acknowledge range done.

5. **Pagination on `/internal/rebalance/keys`** is not an optimization — it is a correctness requirement. Without it, large nodes OOM under migration load.

6. **Retries + circuit breaker + deferred cleanup** form a safety net: transient failures are handled automatically, catastrophic failure rates pause for human review, and data is never deleted until migration is confirmed complete.

7. **Verification is the most important missing piece.** Moving data without verifying it arrived correctly is the system's current biggest risk. It is the logical next feature to implement.

8. **The design is tunable.** Every safety/performance knob (`maxConcurrentStreams`, `batchSize`, `circuitBreakerTimeoutMs`, `cleanupDelaySeconds`) is externalized as a config property, allowing the system to be dialed between aggressive and conservative based on environment needs.

---

*EdgeFabric Atlas — Rebalancing Service*
*Java 21 / Spring Boot 3.4.1 / Micrometer / Consistent Hashing*
