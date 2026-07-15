# EdgeFabric — Rebalancing Architecture Plan

## Table of Contents

1. [What is Rebalancing](#1-what-is-rebalancing)
2. [Current Implementation](#2-current-implementation)
3. [Current Architecture Problems](#3-current-architecture-problems)
4. [Industry Standards](#4-industry-standards)
5. [Target Architecture](#5-target-architecture)
6. [Migration Plan — Two Phases](#6-migration-plan--two-phases)
7. [Module Structure Before and After](#7-module-structure-before-and-after)
8. [Azure Infrastructure Before and After](#8-azure-infrastructure-before-and-after)
9. [What Stays the Same](#9-what-stays-the-same)
10. [Jira Story Reference](#10-jira-story-reference)

---

## 1. What is Rebalancing

EdgeFabric uses a **consistent hash ring** to decide which cache nodes own which keys. Each physical node has 100 virtual nodes placed at deterministic positions on a ring spanning `[0, 2^32 - 1]`. Keys are routed by hashing the key and walking clockwise to the nearest virtual node.

When the cluster topology changes — a node joins or leaves — the ring reshuffles. Keys that previously belonged to Node A may now belong to Node B. Without rebalancing, those keys are still physically stored on Node A. Reads routed to Node B will miss. **Rebalancing is the process of physically moving keys from their old owners to their new owners after a topology change.**

```
Before N3 joins:          After N3 joins:
Ring: N1 N2 N1 N2 N1 N2   Ring: N1 N2 N3 N1 N2 N3 N1 N2 N3

Keys in range (20,30]:    Same range now belongs to N3
  → stored on N1          → must be moved from N1 to N3
```

---

## 2. Current Implementation

### 2.1 Component Overview

The current rebalancing system is built across four components:

| Component | Location | Role |
|---|---|---|
| `RebalanceCoordinator` | `rebalance-service` | Listens for MQTT node events, debounces, triggers rebalance |
| `DefaultRingStateTracker` | `rebalance-service` | Captures ring snapshots before/after topology change, computes ownership delta |
| `DefaultMigrationPlanner` | `rebalance-service` | Converts ownership delta into ordered, merged migration tasks |
| `DefaultMigrationExecutor` | `rebalance-service` | **Fetches data from source, writes data to target** (the data relay) |
| `AdaptiveThrottler` | `rebalance-service` | Slows migration when live traffic P95 latency rises |
| `RebalanceInternalController` | `cache-node-service` | Exposes `/keys`, `/data`, `/ack` endpoints for the rebalance-service to call |
| `RebalanceCleanupService` | `cache-node-service` | Deletes migrated keys from source after a 5-minute safety window |
| `MqttSubscriberService` | `edgefabric-core` | Shared MQTT listener used by both LB and rebalance-service |
| `NodeStateSyncService` | `edgefabric-core` | Shared 60s polling of Service Registry as safety net |
| `MigrationBatch` | `edgefabric-core` | Data envelope carrying key-value bytes through the rebalance-service |

### 2.2 Trigger Flow

```
1. A cache node registers with Service Registry
2. SR publishes NODE_ADDED to MQTT broker (node-events topic)
3. rebalance-service MqttSubscriberService receives the message
4. Publishes NodeAddedEvent (Spring ApplicationEvent)

5. HashRingEventListener @Order(1):
   a. captureBeforeSnapshot()  ← ring state BEFORE new node
   b. ring.addNode(newNode)    ← mutate ring

6. RebalanceCoordinator @Order(10):
   a. scheduleRebalance() with 5s debounce
      (if multiple nodes join rapidly, only 1 rebalance fires)
```

### 2.3 Rebalance Execution — 3 Phases

```
PHASE 1 — PLANNING
  DefaultRingStateTracker.computeOwnershipDelta()
    → compare before-snapshot vs after-snapshot
    → for each virtual node position: who owned it before? who owns it now?
    → produce List<RangeOwnershipChange>

  DefaultMigrationPlanner.createPlan()
    → group changes by (sourceNode → targetNode) pair
    → merge adjacent hash ranges into single tasks
      (100 virtual nodes per physical node = up to 100 raw changes per join
       → merged into ≤5 real tasks)
    → sort by priority then range size (largest first)
    → produce List<MigrationTask>

PHASE 2 — MIGRATION
  Semaphore(maxConcurrentStreams=2) — 2 tasks run in parallel

  For each MigrationTask (source→target, rangeStart, rangeEnd):

    Loop (paginated):
      GET source:/internal/rebalance/keys
          ?rangeStart=X&rangeEnd=Y&offset=N&limit=1000
        → source scans its store, returns keys whose hash falls in range

      POST source:/internal/rebalance/data
          body: [key1, key2, ...]
        → source returns { key: {value(base64), contentType, version, ttl} }
        → rebalance-service deserializes into MigrationBatch

      For each key in MigrationBatch:
        PUT target:/cache/{key}
          headers: X-Version, X-Expires, Content-Type
          body: raw bytes
        → target writes key to its in-memory store + WAL

      AdaptiveThrottler.waitIfNeeded()
        → every 5s checks Prometheus P95 latency
        → if P95 > 80% of threshold: double delay (up to 1000ms)
        → if P95 < 50% of threshold for 2 checks: halve delay

    POST source:/internal/rebalance/ack?rangeStart=X&rangeEnd=Y
      → source schedules deferred cleanup (default 5 minutes)
      → after 5 min: deletes all keys in that range

PHASE 3 — CLEANUP
  ringStateTracker.clearSnapshot()
  throttler.reset()
  clusterState → NORMAL
```

### 2.4 Retry and Circuit Breaker

- **Batch-level retry**: 3 attempts with exponential backoff + jitter per 100-key batch
- **Task-level retry**: 5 attempts per migration task (worst case: 3×5 = 15 HTTP attempts per batch)
- **Circuit breaker**: if >20% of tasks fail → pause migration → auto-cancel after 10 minutes

### 2.5 WAL and Rebalancing

Each cache node has its own private WAL file (`cache.wal`). WALs are **not shared** between nodes.

- Keys **written to the target** during migration → go through the normal write path → logged to target's WAL ✅
- Keys **deleted from the source** during cleanup → `RebalanceCleanupService` calls `cacheStore.remove()` directly → **bypasses WAL** ❌

**Bug**: If a source node restarts after cleanup but before WAL compaction, deleted (migrated) keys are replayed from the WAL and reappear as ghost copies. They are invisible to normal operations (LB ring routes to the new owner), but they waste RAM and can cause confusion in future rebalance cycles.

### 2.6 Azure Deployment

```
Azure VNet (epm-icmp)
│
├── ServiceRegistryVM    → [mosquitto :1883] [service-registry :8090]
├── LoadBalancerVM       → [load-balancer :8080]
├── RebalancingVM        → [rebalance-service :8085]   ← dedicated VM
└── CacheNodeVM          → [cache-node-1 :8081] [cache-node-2 :8082] [cache-node-3 :8083]
```

---

## 3. Current Architecture Problems

### Problem 1 — Data Relay (Critical)

The `rebalance-service` sits in the middle of every data transfer:

```
Source Cache Node ──[fetch data]──► rebalance-service ──[write data]──► Target Cache Node
```

**Consequences:**
- All key-value bytes flow through the rebalance-service — **double bandwidth usage**
- rebalance-service holds `MigrationBatch` objects in heap during migration — **memory grows with data size**
- Single point of failure in the data path — rebalance-service crash means partial migration, no atomic handoff

No production distributed caching system (Redis Cluster, Cassandra, DynamoDB, Hazelcast) does this. They all use coordinator-only. The coordinator tells nodes what to move; nodes move data themselves.

### Problem 2 — Dedicated VM for Idle Work

The `RebalancingVM` is a full Azure VM running a Spring Boot application that is **active only when the cluster topology changes** — a rare event in production. It costs money and adds an operational concern (monitoring, patching, health checks) for something that triggers maybe once a week.

### Problem 3 — WAL Cleanup Bug

`RebalanceCleanupService.cleanupRanges()` calls `cacheStore.remove()` directly, bypassing the WAL. Ghost keys reappear after a node restart.

### Problem 4 — Three Modules for a Rarely-Triggered Background Task

`rebalance-service` exists as a separate module and process only because it carries data (Problem 1). Once data relay is removed, the coordinator logic is lightweight enough to live inside `load-balancer-service`. The `edgefabric-core` shared library exists only to share code between LB and RS — once RS merges into LB, `edgefabric-core` has no purpose as a separate module.

---

## 4. Industry Standards

| System | Rebalancing Approach | Data flows through coordinator? | Dedicated coordinator process? |
|---|---|---|---|
| **Redis Cluster** | `redis-cli --cluster reshard` issues `MIGRATE` commands. Source node pushes key directly to target atomically. | ❌ Never | ❌ CLI tool, runs once and exits |
| **Cassandra** | New node announces itself via gossip. Predecessor node streams its token range directly to the new node. | ❌ Never | ❌ Embedded in every node |
| **Kafka** (partition reassignment) | KRaft controller tells source broker to replicate to target. Brokers transfer directly. | ❌ Never | ❌ Embedded controller role on one broker |
| **DynamoDB** | Control plane sends migration commands to storage nodes. Storage nodes transfer peer-to-peer. | ❌ Never | ✅ Yes, but carries zero data bytes |
| **EdgeFabric (current)** | rebalance-service fetches from source, writes to target | ✅ Always | ✅ Yes, and carries all data bytes |

**The universal rule**: the coordinator tells nodes what to move. The nodes move the data themselves. The coordinator never touches a single data byte.

---

## 5. Target Architecture

### 5.1 Phase 1 Target — Coordinator-Only (Option A)

```
rebalance-service sends one command per migration task:
  POST source:/internal/rebalance/push-range
  { targetHost, targetPort, rangeStart, rangeEnd, taskId }

Source cache node handles everything:
  → reads its own keys in range
  → directly PUTs to target node
  → schedules its own cleanup (via cacheService.delete → WAL logged)
  → reports status back

rebalance-service only tracks:
  GET source:/internal/rebalance/push-status/{taskId}
  → polls until COMPLETED or FAILED

Data path:
  Source Cache Node ──[direct PUT]──► Target Cache Node
  rebalance-service: zero data bytes
```

**New cache-node endpoints:**
- `POST /internal/rebalance/push-range` → `202 Accepted` + `{ taskId }`, executes async
- `GET /internal/rebalance/push-status/{taskId}` → `{ status, keysTransferred, errorMessage }`

**Deleted from edgefabric-core:**
- `MigrationBatch.java` — rebalance-service no longer holds data

**Fixed:**
- `RebalanceCleanupService.cleanupRanges()` → `cacheService.delete(key)` instead of `cacheStore.remove(key)` → WAL logged

### 5.2 Phase 2 Target — Merge into Load Balancer (Option B)

Once the rebalance-service is coordinator-only (Phase 1), it becomes lightweight enough to merge into the load-balancer. The Load Balancer already:

- Maintains the same `ConsistentHashRing` (via `ConsistentHashingConfig`)
- Listens to the same MQTT topic (via `MqttSubscriberService`)
- Receives the same `NodeAddedEvent`/`NodeRemovedEvent`
- Has HTTP connection pool to all cache nodes

Moving the coordinator classes (`RebalanceCoordinator`, `DefaultRingStateTracker`, `DefaultMigrationPlanner`, routing to push-range) into LB requires no architectural change — just relocation.

After the merge:
- `rebalance-service` module → **deleted**
- `edgefabric-core` module → **deleted** (no longer needed as shared library; code inlined into LB)
- `RebalancingVM` → **eliminated**

```
Final module structure:
  hashing-core
    └── consistent-hashing-core
            └── load-balancer-service  (routing + rebalance coordination)
  cache-node-service
  service-registry
```

---

## 6. Migration Plan — Two Phases

### Phase 1 — Coordinator-Only (Sprint N) — Jira: EPMICMPAT-[NEW]

**Goal**: Fix the data relay. rebalance-service stops handling data bytes. Fix WAL cleanup bug.

| Step | What | Where |
|---|---|---|
| 1 | Add `POST /internal/rebalance/push-range` + `GET /push-status/{taskId}` | `cache-node-service` |
| 2 | Add `PushRangeRequest`, `PushRangeStatus` model classes | `cache-node-service` |
| 3 | Refactor `DefaultMigrationExecutor` — replace fetch+write loop with `pushRange` command + status poll | `rebalance-service` |
| 4 | Add `pushRange()` and `getPushStatus()` to `CacheNodeClient` + `RestCacheNodeClient` | `rebalance-service` |
| 5 | Delete `MigrationBatch.java` | `edgefabric-core` |
| 6 | Fix `RebalanceCleanupService` — `cacheService.delete()` instead of `cacheStore.remove()` | `cache-node-service` |
| 7 | Update `docker-compose.yml` — co-location comment, `REBALANCE_INTERNAL_SECRET` env | root |

**Tests added:**
- `pushRange_initiatesTransferAndReturns202`
- `pushRange_invalidRange_returns400`
- `pushStatus_inProgress_returnsStatus`
- `pushStatus_unknownTaskId_returns404`
- `DefaultMigrationExecutorTest` — replace batch mock with pushRange/pollStatus mock
- `cleanup_deletedKeysLoggedToWal`
- `cleanup_nodeRestartAfterCleanup_keysNotRestored`

**Deliverable**: data relay eliminated, WAL bug fixed, all existing tests pass, local smoke test passes.

---

### Phase 2 — Merge into Load Balancer (Sprint N+1) — Jira: EPMICMPAT-[TBD]

**Goal**: Delete rebalance-service and edgefabric-core as separate modules. Consolidate into LB.

| Step | What | Where |
|---|---|---|
| 1 | Move coordinator classes into `load-balancer-service` | Classes from `rebalance-service` coordinator/tracking/migration/throttle packages |
| 2 | Inline `edgefabric-core` classes into `load-balancer-service` | `MqttSubscriberService`, `NodeStateSyncService`, `CacheNode`, events, config |
| 3 | Delete `rebalance-service` module | Remove module + directory |
| 4 | Delete `edgefabric-core` module | Remove module + directory |
| 5 | Update parent `pom.xml` — remove both modules | `pom.xml` (root) |
| 6 | Update `docker-compose.yml` — remove `rebalance-service` service block | root |
| 7 | Co-host sub-task: Jenkinsfile + DEPLOYMENT.md — remove RebalancingVM | DevOps |
| 8 | Deallocate `RebalancingVM` on Azure | Azure (one-time manual) |

**Deliverable**: 2 fewer modules, 1 fewer Azure VM, simpler CI/CD pipeline, same functional behaviour.

---

## 7. Module Structure Before and After

### Before (Current)

```
hashing-core
  └── consistent-hashing-core
          └── edgefabric-core          ← shared library
                  ├── load-balancer-service
                  └── rebalance-service   ← separate Spring Boot app
cache-node-service
service-registry
```

Total Java modules: **7**
Spring Boot apps deployed: **4** (LB, RS, Cache Node, SR)

### After Phase 1 (Coordinator-Only)

```
hashing-core
  └── consistent-hashing-core
          └── edgefabric-core          ← still exists, MigrationBatch removed
                  ├── load-balancer-service
                  └── rebalance-service   ← still exists, no longer relays data
cache-node-service
service-registry
```

Total Java modules: **7** (unchanged)
Spring Boot apps deployed: **4** (unchanged, but RS co-hosts on LBvm)

### After Phase 2 (Merged into LB)

```
hashing-core
  └── consistent-hashing-core
          └── load-balancer-service    ← routing + rebalance coordination
cache-node-service
service-registry
```

Total Java modules: **5** (2 deleted)
Spring Boot apps deployed: **3** (RS eliminated)

---

## 8. Azure Infrastructure Before and After

### Before

```
Azure VNet (epm-icmp)
│
├── ServiceRegistryVM    → [mosquitto :1883] [service-registry :8090]
├── LoadBalancerVM       → [load-balancer :8080]
├── RebalancingVM        → [rebalance-service :8085]   ← idle 99% of time
└── CacheNodeVM          → [cache-node-1..3 :8081-8083]
```

### After Phase 1

```
Azure VNet (epm-icmp)
│
├── ServiceRegistryVM    → [mosquitto :1883] [service-registry :8090]
├── LoadBalancerVM       → [load-balancer :8080] [rebalance-service :8085]  ← co-hosted
└── CacheNodeVM          → [cache-node-1..3 :8081-8083]

RebalancingVM → deallocated
```

### After Phase 2

```
Azure VNet (epm-icmp)
│
├── ServiceRegistryVM    → [mosquitto :1883] [service-registry :8090]
├── LoadBalancerVM       → [load-balancer :8080]  ← rebalance coordinator embedded
└── CacheNodeVM          → [cache-node-1..3 :8081-8083]
```

---

## 9. What Stays the Same

Across both phases, none of the following change behaviour:

| Component | Status |
|---|---|
| `RebalanceCoordinator` — debounce, cancel, pause/resume | ✅ Unchanged (relocated in Phase 2) |
| `DefaultRingStateTracker` — before/after snapshot, delta | ✅ Unchanged (relocated in Phase 2) |
| `DefaultMigrationPlanner` — range merging, task sorting | ✅ Unchanged (relocated in Phase 2) |
| `AdaptiveThrottler` — SLO-aware pacing | ✅ Unchanged (relocated in Phase 2) |
| `HashRingEventListener` — `@Order(1)` snapshot timing | ✅ Unchanged |
| Circuit breaker (>20% failure → pause) | ✅ Unchanged |
| Two-level retry (batch + task) with exponential backoff | ✅ Unchanged |
| `/internal/rebalance/start`, `/pause`, `/resume`, `/cancel`, `/status` endpoints | ✅ Unchanged |
| MQTT subscription + NodeStateSyncService 60s polling | ✅ Unchanged |
| Consistent hash ring (100 virtual nodes, RF=3) | ✅ Unchanged |
| Cache node `/internal/rebalance/ack` + deferred cleanup timing | ✅ Unchanged |

---

## 10. Jira Story Reference

| Story | Phase | Summary |
|---|---|---|
| `EPMICMPAT-[NEW]` | Phase 1 + Phase 2 (local) | Refactor Rebalancing to Coordinator-Only Pattern — Eliminate Dedicated Rebalancing Service |
| `EPMICMPAT-[NEW] ST-1` | Phase 2 (deployed) | Remove RebalancingVM from Azure and Update CI/CD Pipeline |

**Story dependency:** `EPMICMPAT-225` (Cache DELETE endpoint) must be completed first — `cacheService.delete()` is required by the WAL cleanup fix in Phase 1.

