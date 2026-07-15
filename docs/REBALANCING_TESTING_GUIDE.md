# EdgeFabric — Rebalancing Testing Guide & Internals Deep Dive

> **Audience:** Developers wanting to understand and manually test the rebalancing mechanism end-to-end.  
> **Scope:** How to trigger rebalancing, observe it, and understand how `rangeStart`/`rangeEnd` are computed.

---

## Table of Contents

1. [End-to-End Rebalancing Test Walkthrough](#1-end-to-end-rebalancing-test-walkthrough)
2. [How rangeStart and rangeEnd Are Computed](#2-how-rangestart-and-rangeend-are-computed)
3. [All Rebalancing API Endpoints](#3-all-rebalancing-api-endpoints)
   - [3.1 Load Balancer Endpoints](#31-load-balancer-endpoints)
   - [3.2 Cache Node Endpoints](#32-cache-node-endpoints)
   - [3.3 Full Manual Test Sequence](#33-full-manual-test-sequence)
   - [3.4 Quick Reference Card](#34-quick-reference-card)

---

## 1. End-to-End Rebalancing Test Walkthrough

### Cluster Configuration

```
Nodes:          3 physical nodes (cache-node-1, cache-node-2, cache-node-3)
Virtual nodes:  100 per physical node = 300 virtual nodes on the ring
Ring space:     [0, 2^32-1] = [0, 4,294,967,295]
Hash algorithm: MurmurHash3 (32-bit)
Replication:    RF = 3 (every key is written to 3 nodes)
```

### The Hash Ring (Visual)

```
Ring: 0 ──────────────────────────────────────── 4,294,967,295

300 virtual node positions scattered like:
 pos 42,000,000  → N1
 pos 89,000,000  → N2
 pos 134,000,000 → N3
 pos 198,000,000 → N1
 pos 231,000,000 → N2
 pos 267,000,000 → N3
 ... (300 total)

A write to key "apple":
  hash("apple") via MurmurHash3 = e.g. 1,847,293,821
  Walk clockwise → hits first vnode at pos 1,850,000,000 → N2
  RF=3 → also write to next 2 distinct physical nodes = N3, N1
  Result: "apple" lives on N1, N2, AND N3
```

> **Critical insight:** With RF=3 and 3 nodes, **every key exists on all 3 nodes**.
> Removing a node triggers **no data movement** — the survivors already hold everything.
> **Adding** a node is where transfer happens.

---

### Prerequisites

```powershell
cd C:\Users\SaadAhmad\edgefabric
docker compose up -d

# Wait ~30 seconds for all health checks
docker ps --format "table {{.Names}}\t{{.Status}}"
```

Expected: all 6 containers (`mosquitto`, `service-registry`, `load-balancer`, `cache-node-1/2/3`) show `healthy`.

---

### STEP 1 — Verify Starting State (3 Nodes)

```powershell
# Check which nodes LB knows about
Invoke-RestMethod -Uri "http://localhost:8090/nodes" | ConvertTo-Json -Depth 3

# Check rebalance status (should be NORMAL, 0 tasks)
Invoke-RestMethod -Uri "http://localhost:8080/internal/rebalance/status" | ConvertTo-Json
```

Expected output:
```json
{
  "clusterState": "NORMAL",
  "totalTasks": 0,
  "completedTasks": 0,
  "keysTransferred": 0
}
```

---

### STEP 2 — PUT 10 Keys

```powershell
$keys = @("apple","banana","cherry","date","elderberry","fig","grape","honeydew","kiwi","lemon")
foreach ($key in $keys) {
    $body = [System.Text.Encoding]::UTF8.GetBytes("value-$key")
    Invoke-RestMethod -Method Put `
        -Uri "http://localhost:8080/cache/client1/fruits/$key" `
        -Body $body `
        -ContentType "text/plain"
    Write-Host "PUT $key → OK"
}
```

**What happens internally:**
- LB hashes the full key path via MurmurHash3 → gets a ring position → identifies primary node
- With RF=3, writes to 3 nodes (quorum = 2/3 needed to succeed)
- Each node saves to in-memory store + WAL

---

### STEP 3 — Verify All 3 Nodes Have All 10 Keys

```powershell
# Query each node DIRECTLY (bypass LB) to see what's physically stored
foreach ($port in @(8081, 8082, 8083)) {
    $count = (Invoke-RestMethod "http://localhost:$port/internal/rebalance/keys?rangeStart=0&rangeEnd=4294967295").keys.Count
    Write-Host "cache-node on port $port has $count keys"
}
```

Expected: **all 3 nodes show 10 keys** — proof that RF=3 = full replication.

```powershell
# See keys sorted by their MurmurHash3 values (actual ring positions)
$response = Invoke-RestMethod "http://localhost:8081/internal/rebalance/keys?rangeStart=0&rangeEnd=4294967295"
$response.keys | ForEach-Object { Write-Host "Key: $_" }
```

---

### STEP 4 — Stop Node-3 (Simulate Failure)

```powershell
docker stop cache-node-3
Write-Host "Node 3 stopped. Watching logs..."
```

**Automatic chain of events:**
```
1. cache-node-1 pings cache-node-3 via UDP every ~1s (SWIM protocol)
2. After 3 missed pings → node-3 marked SUSPECT
3. After suspicion timeout → node-3 marked FAILED
4. node-1 calls: DELETE http://service-registry:8090/nodes/cache-node-3
5. SR publishes: MQTT → topic "node-events" → { type: NODE_REMOVED, nodeId: cache-node-3 }
6. LB MqttSubscriberService receives → fires NodeRemovedEvent
7. HashRingEventListener @Order(1):
      ringStateTracker.captureBeforeSnapshot()   ← saves 300 vnodes (N1×100 + N2×100 + N3×100)
      ring.removeNode(cache-node-3)              ← ring shrinks to 200 vnodes
8. RebalanceCoordinator @Order(10):
      scheduleRebalance() with 5s debounce
9. After 5s: rebalance fires
      computeDelta(unavailableNodeIds={"cache-node-3"})
      BEFORE: each position owned by N1+N2+N3
      AFTER:  each position owned by N1+N2 only
      N3 is gone → no new owners → EMPTY delta = 0 migration tasks
10. clusterState → NORMAL immediately
```

```powershell
# Wait for SWIM detection (~15s), then check status
Start-Sleep 15
Invoke-RestMethod -Uri "http://localhost:8080/internal/rebalance/status" | ConvertTo-Json
```

Expected: **`totalTasks: 0`** — no movement needed, N1 and N2 already hold all keys.

```powershell
# Verify all 10 keys still readable (quorum = 2, exactly 2 nodes alive = 2/2 = satisfied)
foreach ($key in @("apple","banana","cherry","date","elderberry","fig","grape","honeydew","kiwi","lemon")) {
    $result = Invoke-RestMethod "http://localhost:8080/cache/client1/fruits/$key"
    Write-Host "GET $key → $result"
}
```

---

### STEP 5 — Start Node-3 Again (Triggers Real Rebalancing)

```powershell
docker start cache-node-3
Write-Host "Node 3 starting... waiting for registration"
Start-Sleep 20  # JVM start → bind UDP → self-register with SR → SR publishes MQTT
```

**Automatic chain of events:**
```
1. cache-node-3 starts, calls: POST http://service-registry:8090/nodes { host, port }
2. SR publishes: MQTT → { type: NODE_ADDED, nodeId: cache-node-3 }
3. LB receives NodeAddedEvent
4. HashRingEventListener @Order(1):
      ringStateTracker.captureBeforeSnapshot()   ← saves 200 vnodes (N1×100 + N2×100)
                                                    ← THIS IS THE "BEFORE" SNAPSHOT
      ring.addNode(cache-node-3)                 ← ring grows back to 300 vnodes

5. RebalanceCoordinator @Order(10):
      scheduleRebalance() with 5s debounce

6. After 5s — rebalance executes:
   DefaultRingStateTracker.computeDelta():
     BEFORE: 200 vnodes → N1 and N2 only
     AFTER:  300 vnodes → N3's 100 virtual positions are back
     N3 is a NEW owner at each of its 100 vnode positions
     → 100 raw RangeOwnershipChanges produced

   DefaultMigrationPlanner.createPlan():
     Groups by pair: N1→N3, N2→N3
     Sorts by rangeStart, merges adjacent ranges
     → ~3–8 merged MigrationTasks

   DefaultMigrationExecutor:
     For each task: POST source/internal/rebalance/push-range { target, rangeStart, rangeEnd }
     Source node pushes keys DIRECTLY to target (peer-to-peer, LB never touches data bytes)
     Polls GET push-status/{taskId} until COMPLETED
```

```powershell
# Watch rebalance status in real-time
for ($i = 0; $i -lt 20; $i++) {
    $status = Invoke-RestMethod "http://localhost:8080/internal/rebalance/status"
    Write-Host "State=$($status.clusterState) Tasks=$($status.totalTasks) Done=$($status.completedTasks) KeysMoved=$($status.keysTransferred)"
    if ($status.clusterState -eq "NORMAL" -and $status.totalTasks -gt 0) {
        Write-Host "✅ Rebalance complete!"
        break
    }
    Start-Sleep 3
}
```

State transition you will observe: `NORMAL` → `REBALANCING` → `NORMAL`

---

### STEP 6 — Verify Keys After Rebalance

```powershell
# All 3 nodes should again hold all 10 keys
foreach ($port in @(8081, 8082, 8083)) {
    $response = Invoke-RestMethod "http://localhost:$port/internal/rebalance/keys?rangeStart=0&rangeEnd=4294967295"
    Write-Host "Port $port → $($response.keys.Count) keys: $($response.keys -join ', ')"
}

# Final status — see transfer counts
Invoke-RestMethod "http://localhost:8080/internal/rebalance/status" | ConvertTo-Json
```

---

### STEP 7 — Manual Push-Range Test

Directly instruct a node to push a specific hash range to another node (bypasses the coordinator):

```powershell
$body = @{
    targetHost = "cache-node-3"
    targetPort = 8083
    rangeStart = 0
    rangeEnd   = 2147483648     # first half of ring
    taskId     = "manual-test-001"
} | ConvertTo-Json

$response = Invoke-RestMethod -Method Post `
    -Uri "http://localhost:8081/internal/rebalance/push-range" `
    -Body $body -ContentType "application/json"

Write-Host "TaskId: $($response.taskId)"

# Poll status until done
$taskId = $response.taskId
for ($i = 0; $i -lt 30; $i++) {
    $status = Invoke-RestMethod "http://localhost:8081/internal/rebalance/push-status/$taskId"
    Write-Host "Status: $($status.status) | Keys transferred: $($status.keysTransferred)"
    if ($status.status -eq "COMPLETED" -or $status.status -eq "FAILED") { break }
    Start-Sleep 2
}
```

---

### What Is Stored in the Snapshot?

```
BEFORE snapshot (captured by HashRingEventListener @Order(1) before ring mutation):
  NavigableMap<Long, CacheNode>  — sorted map of ring position → owning node
  {
    42,000,000  → CacheNode{id="cache-node-1", host="cache-node-1", port=8081}
    89,000,000  → CacheNode{id="cache-node-2", host="cache-node-2", port=8082}
    134,000,000 → CacheNode{id="cache-node-1"}
    198,000,000 → CacheNode{id="cache-node-2"}
    ...200 entries total (2 nodes × 100 vnodes each)
  }

AFTER snapshot (live ring state after addNode/removeNode):
  {
    42,000,000  → CacheNode{id="cache-node-1"}
    89,000,000  → CacheNode{id="cache-node-2"}
    113,000,000 → CacheNode{id="cache-node-3"}   ← NEW
    134,000,000 → CacheNode{id="cache-node-1"}
    ...300 entries total (3 nodes × 100 vnodes each)
  }
```

---

### Summary Table

| Event | Before Snapshot | After Snapshot | Delta | Keys Moved |
|---|---|---|---|---|
| Node-3 **removed** | N1×100 + N2×100 + N3×100 = 300 vnodes | N1×100 + N2×100 = 200 vnodes | 0 (N1, N2 already had all data) | **0** |
| Node-3 **added back** | N1×100 + N2×100 = 200 vnodes | + N3×100 = 300 vnodes | ~100 raw → ~3–8 merged tasks | **~30% of keys** |
| Scale 2 → 4 nodes | 200 vnodes | 400 vnodes | ~200 raw changes, 4 task pairs | **~50% of keys** |

---

## 2. How rangeStart and rangeEnd Are Computed

### The Core Rule (from `DefaultRingStateTracker.java`)

```java
List<Long> vnodePositions = new ArrayList<>(newRing.keySet()); // sorted ascending

for (int i = 0; i < vnodePositions.size(); i++) {
    long currentPos  = vnodePositions.get(i);
    long previousPos = (i == 0) ? vnodePositions.getLast()   // wrap-around for first entry
                                : vnodePositions.get(i - 1);

    // The RANGE this vnode is responsible for:
    rangeStart = previousPos   // start of the slice (from previous vnode)
    rangeEnd   = currentPos    // end of the slice (this vnode's position)

    // A key belongs here if:  hash(key) >= rangeStart  &&  hash(key) < rangeEnd
}
```

**A key "owns" a range** means: every key whose `MurmurHash3 value ∈ [rangeStart, rangeEnd)` is owned by the node at `currentPos`.

---

### Concrete Example — Simplified Ring (3 vnodes per node)

#### BEFORE Snapshot — 2 Nodes (N3 was stopped)

```
Sorted ring positions:
  Position   │  Owner
  ───────────┼────────
  100        │  N1
  200        │  N2
  300        │  N1
  400        │  N2
  500        │  N1
  600        │  N2
```

Key routing with RF=3:  
`hash("someKey") = 250` → walk clockwise from 250 → first vnode at 300 → owner = N1.  
With RF=3 and only 2 physical nodes: N1 + N2 both own **everything**.

---

#### AFTER Snapshot — N3 Joins, Inserts 3 New Positions (150, 350, 550)

```
Sorted ring positions:
  Position   │  Owner
  ───────────┼────────
  100        │  N1
  150        │  N3   ← NEW
  200        │  N2
  300        │  N1
  350        │  N3   ← NEW
  400        │  N2
  500        │  N1
  550        │  N3   ← NEW
  600        │  N2
```

---

#### Delta Loop — Iterating AFTER Ring Positions

```
i=0: currentPos=100, previousPos=600 (wraps to last)  → range [600, 100)  ← wrap-around range
i=1: currentPos=150, previousPos=100                  → range [100, 150)  ← N3's new range
i=2: currentPos=200, previousPos=150                  → range [150, 200)
i=3: currentPos=300, previousPos=200                  → range [200, 300)
i=4: currentPos=350, previousPos=300                  → range [300, 350)  ← N3's new range
i=5: currentPos=400, previousPos=350                  → range [350, 400)
i=6: currentPos=500, previousPos=400                  → range [400, 500)
i=7: currentPos=550, previousPos=500                  → range [500, 550)  ← N3's new range
i=8: currentPos=600, previousPos=550                  → range [550, 600)
```

---

#### Ownership Check for Range [100, 150) at i=1

```
getOwnersFromSnapshot(newRing, pos=150, RF=3):
  Walk clockwise from 150 in AFTER ring:
    150 → N3  ← 1st distinct
    200 → N2  ← 2nd distinct
    300 → N1  ← 3rd distinct
  newOwners = [N3, N2, N1]

getOwnersFromSnapshot(oldRing, pos=150, RF=3):
  Walk clockwise from 150 in BEFORE ring (150 doesn't exist):
    200 → N2  ← 1st distinct
    300 → N1  ← 2nd distinct
    (only 2 physical nodes exist, can't get 3rd)
  oldOwners = [N2, N1]

Compare newOwners vs oldOwners:
  N3 is in newOwners but NOT in oldOwners → N3 is a NEW owner of this range!
  N2 already owned it → no action
  N1 already owned it → no action

findBestSource(oldOwners=[N2, N1]):
  Both N2 and N1 are valid sources
  Pick N2 (first in the list, not unavailable)

Result:
  RangeOwnershipChange(rangeStart=100, rangeEnd=150, gaining=N3, losing=N2)
```

**Translation:** "Any key with `hash ∈ [100, 150)` must be pushed from N2 → N3."

---

#### All 3 Ownership Changes Produced

```
RangeOwnershipChange(rangeStart=100, rangeEnd=150, gaining=N3, losing=N2)
RangeOwnershipChange(rangeStart=300, rangeEnd=350, gaining=N3, losing=N2)
RangeOwnershipChange(rangeStart=500, rangeEnd=550, gaining=N3, losing=N1)
```

---

#### Migration Planner — Merging Adjacent Ranges

```
DefaultMigrationPlanner groups by source→target pair:

  Group "N2→N3": [100,150) and [300,350)
    mergeAndCreateTasks():
      Sort by rangeStart: [100,150), [300,350)
      Are they adjacent? 150 == 300? NO → NOT merged → 2 separate tasks

  Group "N1→N3": [500,550)
    → 1 task

Final MigrationTasks (sorted LARGEST range first):
  Task 1: source=N2, target=N3, rangeStart=100, rangeEnd=150   (size=50)
  Task 2: source=N2, target=N3, rangeStart=300, rangeEnd=350   (size=50)
  Task 3: source=N1, target=N3, rangeStart=500, rangeEnd=550   (size=50)
```

> **Merge happens only when `range1.end == range2.start` exactly** — consecutive virtual node slots.
> With real 100-vnode rings this occurs frequently due to clustering of random vnode placements.

---

#### Which Keys Actually Move?

```
Your 10 keys (apple, banana, cherry...):
  Each has a MurmurHash3 value in [0, 4,294,967,295]

  hash("apple")      = 127,000,000  → falls in [100, 150)?  YES → pushed N2 → N3
  hash("banana")     = 320,000,000  → falls in [300, 350)?  YES → pushed N2 → N3
  hash("cherry")     = 512,000,000  → falls in [500, 550)?  YES → pushed N1 → N3
  hash("date")       = 250,000,000  → none of the 3 ranges  NO  → stays on N1/N2
  hash("grape")      = 780,000,000  → none of the 3 ranges  NO  → stays on N1/N2
```

---

#### The Wrap-Around Case (`isInRange` in `HashRangeUtils.java`)

```java
public static boolean isInRange(long hash, long rangeStart, long rangeEnd) {
    if (rangeStart <= rangeEnd) {
        return hash >= rangeStart && hash < rangeEnd;  // normal case
    }
    // Wrap-around: range crosses the 0 boundary of the ring
    return hash >= rangeStart || hash < rangeEnd;
}
```

Example:
```
Normal:       isInRange(hash=127, start=100, end=150)
              127 >= 100 && 127 < 150 → TRUE ✅

Wrap-around:  isInRange(hash=50, start=600, end=100)
              start > end → wrap mode
              50 >= 600? NO  ||  50 < 100? YES → TRUE ✅
              (key "50" wraps past the ring boundary and belongs to vnode at 100)
```

---

### Full Visual Summary

```
Ring (simplified, 9 vnodes after N3 joins):

  0──100──150──200──300──350──400──500──550──600── 4.2B (wraps to 0)
      N1   N3   N2   N1   N3   N2   N1   N3   N2

  Range [100,150) → hashes 100 to 149 → N3 is new owner → Task: N2 pushes to N3
  Range [300,350) → hashes 300 to 349 → N3 is new owner → Task: N2 pushes to N3
  Range [500,550) → hashes 500 to 549 → N3 is new owner → Task: N1 pushes to N3

  Keys outside those 3 ranges → N1/N2 owned them before AND after → NO movement
```

**Bottom line:**
- `rangeStart` = position of the **previous vnode** on the sorted ring
- `rangeEnd` = position of **N3's new vnode** on the ring
- Every key whose `MurmurHash3(key)` lands between those two numbers physically moves from the old owner to N3 via a direct peer-to-peer push (source node → target node, LB coordinator sends zero data bytes)


````
This is the description of what the code block changes:
<changeDescription>
Append a complete Section 3 — All Rebalancing API Endpoints Reference to the guide, with exact request bodies and real captured expected outputs for every endpoint across both services.
</changeDescription>

This is the code block that represents the suggested code change:
````markdown
// ...existing code...

---

## 3. All Rebalancing API Endpoints

> **Swagger UIs (open in browser):**
> - Load Balancer: http://localhost:8080/swagger-ui/index.html
> - Cache Node 1:  http://localhost:8081/swagger-ui/index.html
> - Cache Node 2:  http://localhost:8082/swagger-ui/index.html
> - Cache Node 3:  http://localhost:8083/swagger-ui/index.html

The rebalancing API is split across two services:

| Service | Port | Responsibility |
|---|---|---|
| **Load Balancer** | 8080 | Coordinator: trigger, pause, resume, cancel, status, throttle |
| **Cache Node 1/2/3** | 8081/8082/8083 | Data worker: enumerate keys, fetch data, push range, ack cleanup |

---

### 3.1 Load Balancer Endpoints

---

#### `GET /internal/rebalance/status`

**Purpose:** Check the current rebalance state — tasks, progress, keys moved, throttle.  
**When to use:** Anytime. Poll this during a rebalance to watch it live.

```powershell
Invoke-RestMethod "http://localhost:8080/internal/rebalance/status" | ConvertTo-Json
```

**Request body:** None

**Expected output (idle state):**
```json
{
  "clusterState": "NORMAL",
  "totalTasks": 0,
  "completedTasks": 0,
  "failedTasks": 0,
  "pendingTasks": 0,
  "inProgressTasks": 0,
  "progress": 0.0,
  "keysTransferred": 0,
  "bytesTransferred": 0,
  "estimatedSecondsRemaining": 0,
  "startedAt": null,
  "currentThrottleDelayMs": 1
}
```

**Expected output (after rebalance completes):**
```json
{
  "clusterState": "NORMAL",
  "totalTasks": 112,
  "completedTasks": 112,
  "failedTasks": 0,
  "pendingTasks": 0,
  "inProgressTasks": 0,
  "progress": 1.0,
  "keysTransferred": 11,
  "bytesTransferred": 0,
  "estimatedSecondsRemaining": 0,
  "startedAt": "2026-05-21T05:44:14.654554621Z",
  "currentThrottleDelayMs": 1
}
```

**Field meanings:**
| Field | Meaning |
|---|---|
| `clusterState` | `NORMAL` / `REBALANCING` / `DEGRADED` |
| `totalTasks` | Migration tasks created (each = one source→target range) |
| `completedTasks` | Tasks finished successfully |
| `failedTasks` | Tasks that exceeded retry limit |
| `progress` | 0.0 → 1.0 (completedTasks / totalTasks) |
| `keysTransferred` | Total keys physically moved across all tasks |
| `currentThrottleDelayMs` | Current per-batch delay (adaptive throttling) |

---

#### `POST /internal/rebalance/start`

**Purpose:** Manually trigger a rebalance without waiting for a node event.  
**When to use:** Debugging, or if you suspect the coordinator missed an MQTT event.

```powershell
Invoke-RestMethod -Method Post "http://localhost:8080/internal/rebalance/start" | ConvertTo-Json
```

**Request body:** None

**Expected output:**
```json
{
  "message": "Rebalance triggered"
}
```

**If rebalance already running:**
```json
{
  "message": "Rebalance already in progress"
}
```
HTTP status: `400 Bad Request`

---

#### `POST /internal/rebalance/pause`

**Purpose:** Pause an in-flight rebalance mid-execution (between tasks).  
**When to use:** If live traffic latency spikes during migration and you want to halt transfers temporarily.

```powershell
Invoke-RestMethod -Method Post "http://localhost:8080/internal/rebalance/pause" | ConvertTo-Json
```

**Request body:** None

**Expected output:**
```json
{
  "message": "Rebalance paused"
}
```

> Note: Already-executing tasks finish; only pending/queued tasks stop.

---

#### `POST /internal/rebalance/resume`

**Purpose:** Resume a paused rebalance.

```powershell
Invoke-RestMethod -Method Post "http://localhost:8080/internal/rebalance/resume" | ConvertTo-Json
```

**Request body:** None

**Expected output:**
```json
{
  "message": "Rebalance resumed"
}
```

---

#### `POST /internal/rebalance/cancel`

**Purpose:** Abort the entire rebalance. Partially migrated data stays on both source and target — no rollback.  
**When to use:** Emergency abort only. Data is still safe (source hasn't cleaned up yet — cleanup has a 5-min delay).

```powershell
Invoke-RestMethod -Method Post "http://localhost:8080/internal/rebalance/cancel" | ConvertTo-Json
```

**Request body:** None

**Expected output:**
```json
{
  "message": "Rebalance cancellation requested"
}
```

---

#### `PUT /internal/rebalance/throttle?delayMs={ms}`

**Purpose:** Manually set the per-batch delay between push operations.  
**When to use:** Slow down migration if it's impacting live traffic. `0` = full speed. `1000` = 1s pause per batch.

```powershell
# Slow down to 200ms per batch
Invoke-RestMethod -Method Put "http://localhost:8080/internal/rebalance/throttle?delayMs=200" | ConvertTo-Json

# Full speed (default)
Invoke-RestMethod -Method Put "http://localhost:8080/internal/rebalance/throttle?delayMs=0" | ConvertTo-Json
```

**Request body:** None (parameter is a query param)

**Expected output:**
```json
{
  "message": "Throttle delay updated",
  "currentDelayMs": 200
}
```

---

### 3.2 Cache Node Endpoints

> All cache node endpoints are identical across nodes 1/2/3. Use the port of whichever node you want to inspect/instruct.

---

#### `GET /internal/rebalance/keys`

**Purpose:** List all keys stored on this node whose `MurmurHash3(key)` falls within `[rangeStart, rangeEnd)`.  
**When to use:** Inspect what's physically on a node. Paginate with `offset` + `limit` for large datasets.

```powershell
# All keys on node-1 (full ring range)
Invoke-RestMethod "http://localhost:8081/internal/rebalance/keys?rangeStart=0&rangeEnd=4294967295" | ConvertTo-Json

# First half of ring only, max 5 keys
Invoke-RestMethod "http://localhost:8081/internal/rebalance/keys?rangeStart=0&rangeEnd=2147483648&offset=0&limit=5" | ConvertTo-Json

# Next page (offset=5)
Invoke-RestMethod "http://localhost:8081/internal/rebalance/keys?rangeStart=0&rangeEnd=2147483648&offset=5&limit=5" | ConvertTo-Json
```

**Query parameters:**
| Param | Required | Default | Description |
|---|---|---|---|
| `rangeStart` | ✅ | — | Start of hash range (inclusive), min `0` |
| `rangeEnd` | ✅ | — | End of hash range (exclusive), max `4294967295` |
| `offset` | ❌ | `0` | Number of matching keys to skip (pagination) |
| `limit` | ❌ | `1000` | Max keys to return (hard cap: 5000) |

**Expected output:**
```json
{
  "keys": [
    "client1:space1:epsilon",
    "demo:fruit:fig",
    "client1:fruits:mango",
    "demo:fruit:cherry",
    "demo:fruit:banana"
  ],
  "nextOffset": 5,
  "hasMore": true
}
```

**Field meanings:**
| Field | Meaning |
|---|---|
| `keys` | Keys sorted by their MurmurHash3 position on the ring (ascending) |
| `nextOffset` | Pass this as `offset` in the next request to get the next page |
| `hasMore` | `true` = more keys exist beyond this page |

---

#### `POST /internal/rebalance/data`

**Purpose:** Fetch full entry data (value + metadata) for a list of specific keys.  
**When to use:** Inspect actual cached values on a node. The coordinator uses this internally (old pattern); you can use it for debugging.

```powershell
$body = '["demo:fruit:apple", "demo:fruit:banana"]'
Invoke-RestMethod -Method Post `
    -Uri "http://localhost:8081/internal/rebalance/data" `
    -Body $body `
    -ContentType "application/json" | ConvertTo-Json -Depth 5
```

**Request body:**
```json
["demo:fruit:apple", "demo:fruit:banana"]
```
A JSON array of key strings. Keys that don't exist on this node are silently omitted from the response.

**Expected output:**
```json
{
  "demo:fruit:apple": {
    "value": "W2FwcGxlLXZhbHVlXQ==",
    "contentType": "text/plain",
    "version": 1779172702229,
    "ttl": 60000
  },
  "demo:fruit:banana": {
    "value": "W2JhbmFuYS12YWx1ZV0=",
    "contentType": "text/plain",
    "version": 1779172702339,
    "ttl": 60000
  }
}
```

**Field meanings:**
| Field | Meaning |
|---|---|
| `value` | Cache value encoded as **Base64** |
| `contentType` | Original `Content-Type` when the key was PUT |
| `version` | `System.currentTimeMillis()` at write time — higher wins on conflict |
| `ttl` | Remaining TTL in milliseconds |

**Decode the value:**
```powershell
$base64 = "W2FwcGxlLXZhbHVlXQ=="
[System.Text.Encoding]::UTF8.GetString([System.Convert]::FromBase64String($base64))
# Output: [apple-value]
```

---

#### `POST /internal/rebalance/push-range`

**Purpose:** Tell **this node** to push all keys in the given hash range **directly** to the target node. Returns immediately with a `taskId` — the push runs async.  
**When to use:** The main rebalance command. The coordinator calls this for every migration task. You can also call it manually.

```powershell
$body = @{
    targetHost = "cache-node-2"   # Docker container name (internal network)
    targetPort = 8082
    rangeStart = 0
    rangeEnd   = 1000000000
} | ConvertTo-Json

$response = Invoke-RestMethod -Method Post `
    -Uri "http://localhost:8081/internal/rebalance/push-range" `
    -Body $body `
    -ContentType "application/json"

$response | ConvertTo-Json
Write-Host "Task ID: $($response.taskId)"
```

**Request body:**
```json
{
  "targetHost": "cache-node-2",
  "targetPort": 8082,
  "rangeStart": 0,
  "rangeEnd": 1000000000
}
```

| Field | Description |
|---|---|
| `targetHost` | Hostname/container name of the target cache node |
| `targetPort` | HTTP port of the target cache node (8082 or 8083) |
| `rangeStart` | Start of hash range to push (inclusive) |
| `rangeEnd` | End of hash range to push (exclusive) |

**Expected output (HTTP 202 Accepted):**
```json
{
  "taskId": "ff948d8c-1ddb-4c1e-9e2f-9490f78f765c"
}
```

> The `taskId` is a UUID. Use it immediately with `GET /push-status/{taskId}` to track progress.

**What happens after you call this:**
```
Node-1 (source):
  1. Scans its store for keys where hash(key) ∈ [rangeStart, rangeEnd)
  2. For each matching key: PUT http://cache-node-2:8082/cache/{key}
     (direct HTTP, no LB involved)
  3. On completion: marks task COMPLETED
  4. Schedules cleanup of those keys after 5-minute safety window
```

---

#### `GET /internal/rebalance/push-status/{taskId}`

**Purpose:** Poll the status of a previously submitted `push-range` task.

```powershell
$taskId = "ff948d8c-1ddb-4c1e-9e2f-9490f78f765c"
Invoke-RestMethod "http://localhost:8081/internal/rebalance/push-status/$taskId" | ConvertTo-Json
```

**Request body:** None

**Expected output (while running):**
```json
{
  "taskId": "ff948d8c-1ddb-4c1e-9e2f-9490f78f765c",
  "status": "IN_PROGRESS",
  "keysTransferred": 3,
  "errorMessage": null
}
```

**Expected output (completed):**
```json
{
  "taskId": "ff948d8c-1ddb-4c1e-9e2f-9490f78f765c",
  "status": "COMPLETED",
  "keysTransferred": 5,
  "errorMessage": null
}
```

**Expected output (failed):**
```json
{
  "taskId": "ff948d8c-1ddb-4c1e-9e2f-9490f78f765c",
  "status": "FAILED",
  "keysTransferred": 2,
  "errorMessage": "Connection refused: cache-node-3:8083"
}
```

**Expected output (unknown taskId — HTTP 404):**
```
HTTP 404 Not Found
```

**Status values:**
| Status | Meaning |
|---|---|
| `IN_PROGRESS` | Push is running, `keysTransferred` updates as keys are sent |
| `COMPLETED` | All keys in the range were pushed to target |
| `FAILED` | Transfer failed after retries; `errorMessage` explains why |

**Poll pattern:**
```powershell
$taskId = "ff948d8c-1ddb-4c1e-9e2f-9490f78f765c"
do {
    $status = Invoke-RestMethod "http://localhost:8081/internal/rebalance/push-status/$taskId"
    Write-Host "Status: $($status.status) | Keys: $($status.keysTransferred)"
    Start-Sleep 2
} while ($status.status -eq "IN_PROGRESS")
Write-Host "Final: $($status.status)"
```

---

#### `POST /internal/rebalance/ack`

**Purpose:** Signal that migration of a hash range is complete. The source node schedules **deferred cleanup** — keys in this range are deleted after 5 minutes (configurable via `rebalance.cleanup-delay-seconds`).  
**When to use:** The coordinator calls this automatically after every completed push-range. You can call it manually to force cleanup scheduling.

```powershell
Invoke-RestMethod -Method Post `
    "http://localhost:8081/internal/rebalance/ack?rangeStart=0&rangeEnd=1000000000" | ConvertTo-Json
```

**Request body:** None (parameters are query params)

**Query parameters:**
| Param | Required | Description |
|---|---|---|
| `rangeStart` | ✅ | Start of hash range that was migrated |
| `rangeEnd` | ✅ | End of hash range that was migrated |

**Expected output:**
```json
{
  "status": "acknowledged",
  "rangeStart": "0",
  "rangeEnd": "1000000000"
}
```

> **What happens after ack:** After 300 seconds (5 min), `RebalanceCleanupService` calls `cacheService.delete(key)` for each key in the range — which is WAL-logged, so no ghost keys on restart.

---

### 3.3 Full Manual Test Sequence

Run this in order to test every endpoint end-to-end:

```powershell
# ─────────────────────────────────────────────
# 0. Setup: PUT some data
# ─────────────────────────────────────────────
foreach ($key in @("apple","banana","cherry","date","fig")) {
    $body = [System.Text.Encoding]::UTF8.GetBytes("value-$key")
    Invoke-RestMethod -Method Put "http://localhost:8080/cache/demo/fruits/$key" -Body $body -ContentType "text/plain"
}
Write-Host "✅ Data loaded"

# ─────────────────────────────────────────────
# 1. LB: Check status (should be NORMAL, 0 tasks)
# ─────────────────────────────────────────────
Invoke-RestMethod "http://localhost:8080/internal/rebalance/status" | ConvertTo-Json

# ────────────────────────────────────────────
# 2. CN1: List all keys on node-1
# ─────────────────────────────────────────────
Invoke-RestMethod "http://localhost:8081/internal/rebalance/keys?rangeStart=0&rangeEnd=4294967295" | ConvertTo-Json

# ─────────────────────────────────────────────
# 3. CN1: Fetch data for 2 keys
# ─────────────────────────────────────────────
$dataBody = '["demo:fruits:apple","demo:fruits:banana"]'
Invoke-RestMethod -Method Post "http://localhost:8081/internal/rebalance/data" -Body $dataBody -ContentType "application/json" | ConvertTo-Json -Depth 5

# ─────────────────────────────────────────────
# 4. LB: Throttle to 100ms between batches
# ─────────────────────────────────────────────
Invoke-RestMethod -Method Put "http://localhost:8080/internal/rebalance/throttle?delayMs=100" | ConvertTo-Json

# ─────────────────────────────────────────────
# 5. LB: Manually trigger rebalance
# ─────────────────────────────────────────────
Invoke-RestMethod -Method Post "http://localhost:8080/internal/rebalance/start" | ConvertTo-Json

# ─────────────────────────────────────────────
# 6. LB: Pause rebalance
# ─────────────────────────────────────────────
Invoke-RestMethod -Method Post "http://localhost:8080/internal/rebalance/pause" | ConvertTo-Json

# ─────────────────────────────────────────────
# 7. LB: Resume rebalance
# ─────────────────────────────────────────────
Invoke-RestMethod -Method Post "http://localhost:8080/internal/rebalance/resume" | ConvertTo-Json

# ─────────────────────────────────────────────
# 8. CN1: Push hash range directly to node-2
# ─────────────────────────────────────────────
$pushBody = '{"targetHost":"cache-node-2","targetPort":8082,"rangeStart":0,"rangeEnd":2000000000}'
$pushResp = Invoke-RestMethod -Method Post "http://localhost:8081/internal/rebalance/push-range" -Body $pushBody -ContentType "application/json"
Write-Host "Push TaskId: $($pushResp.taskId)"

# ─────────────────────────────────────────────
# 9. CN1: Poll until push completes
# ─────────────────────────────────────────────
do {
    $s = Invoke-RestMethod "http://localhost:8081/internal/rebalance/push-status/$($pushResp.taskId)"
    Write-Host "Status: $($s.status) | Keys: $($s.keysTransferred)"
    Start-Sleep 2
} while ($s.status -eq "IN_PROGRESS")

# ─────────────────────────────────────────────
# 10. CN1: Acknowledge range (schedules 5-min cleanup)
# ─────────────────────────────────────────────
Invoke-RestMethod -Method Post "http://localhost:8081/internal/rebalance/ack?rangeStart=0&rangeEnd=2000000000" | ConvertTo-Json

# ─────────────────────────────────────────────
# 11. CN1: Unknown taskId → should return 404
# ─────────────────────────────────────────────
try {
    Invoke-RestMethod "http://localhost:8081/internal/rebalance/push-status/does-not-exist"
} catch {
    Write-Host "Expected 404: $($_.Exception.Response.StatusCode)"
}

# ─────────────────────────────────────────────
# 12. LB: Cancel (clean up coordinator state)
# ─────────────────────────────────────────────
Invoke-RestMethod -Method Post "http://localhost:8080/internal/rebalance/cancel" | ConvertTo-Json

# ─────────────────────────────────────────────
# 13. LB: Reset throttle to default
# ─────────────────────────────────────────────
Invoke-RestMethod -Method Put "http://localhost:8080/internal/rebalance/throttle?delayMs=0" | ConvertTo-Json

Write-Host "✅ All rebalance endpoints tested!"
```

---

### 3.4 Quick Reference Card

| # | Service | Method | Endpoint | Body | Key Output |
|---|---|---|---|---|---|
| 1 | LB | `GET` | `/internal/rebalance/status` | None | `clusterState`, `totalTasks`, `keysTransferred` |
| 2 | LB | `POST` | `/internal/rebalance/start` | None | `"Rebalance triggered"` |
| 3 | LB | `POST` | `/internal/rebalance/pause` | None | `"Rebalance paused"` |
| 4 | LB | `POST` | `/internal/rebalance/resume` | None | `"Rebalance resumed"` |
| 5 | LB | `POST` | `/internal/rebalance/cancel` | None | `"Rebalance cancellation requested"` |
| 6 | LB | `PUT` | `/internal/rebalance/throttle?delayMs=N` | None | `currentDelayMs` |
| 7 | CN | `GET` | `/internal/rebalance/keys?rangeStart=X&rangeEnd=Y` | None | `keys[]`, `hasMore` |
| 8 | CN | `POST` | `/internal/rebalance/data` | `["key1","key2"]` | `{key: {value(b64), version, ttl}}` |
| 9 | CN | `POST` | `/internal/rebalance/push-range` | `{targetHost, targetPort, rangeStart, rangeEnd}` | `taskId` |
| 10 | CN | `GET` | `/internal/rebalance/push-status/{taskId}` | None | `status`, `keysTransferred` |
| 11 | CN | `POST` | `/internal/rebalance/ack?rangeStart=X&rangeEnd=Y` | None | `"acknowledged"` |


