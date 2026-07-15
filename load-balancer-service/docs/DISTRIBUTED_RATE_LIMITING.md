# Distributed Rate Limiting — Technical Design Document

## Load Balancer Service (`load-balancer-service`)

**Author:** EdgeFabric Atlas Team  
**Date:** May 2026  
**Module:** `load-balancer-service`  
**Status:** Implemented

---

## Table of Contents

1. [Introduction and Problem Statement](#1-introduction-and-problem-statement)
2. [Goals and Non-Goals](#2-goals-and-non-goals)
3. [High-Level Architecture Overview](#3-high-level-architecture-overview)
4. [End-to-End Request Lifecycle](#4-end-to-end-request-lifecycle)
5. [Algorithm Selection: Sliding Window Counter](#5-algorithm-selection-sliding-window-counter)
6. [Rate Limit Enforcement Model](#6-rate-limit-enforcement-model)
7. [Distributed Synchronization Strategy](#7-distributed-synchronization-strategy)
8. [Concurrency and Thread-Safety](#8-concurrency-and-thread-safety)
9. [Failure Scenarios and Fallback Behavior](#9-failure-scenarios-and-fallback-behavior)
10. [Scalability Considerations](#10-scalability-considerations)
11. [Monitoring and Observability](#11-monitoring-and-observability)
12. [Configuration Strategy](#12-configuration-strategy)
13. [Request Interception Flow](#13-request-interception-flow)
14. [Edge Cases](#14-edge-cases)
15. [Performance Optimizations](#15-performance-optimizations)
16. [Challenges and Solutions](#16-challenges-and-solutions)
17. [Future Improvements](#17-future-improvements)

---

## 1. Introduction and Problem Statement

### Context

The EdgeFabric Atlas Load Balancer is the **single public entry point** for all cache operations. Clients interact with the system via:

```
PUT /cache/{clientId}/{cacheSpace}/{key}   — write
GET /cache/{clientId}/{cacheSpace}/{key}   — read
```

The platform runs **multiple Load Balancer instances** (currently 2, potentially 3+) behind an Azure L4 TCP load balancer. Each LB instance independently routes requests to cache nodes using consistent hashing with quorum-based replication.

### The Problem

Without rate limiting:

1. **A single abusive client** can exhaust system resources, starving other tenants.
2. **Write amplification** — each client PUT fans out to 3 replica writes (replication factor = 3). One unchecked client writing at full speed generates 3× the actual node traffic.
3. **No global protection** — a traffic spike from any combination of clients can overwhelm the cache node cluster.

### Why Distributed Rate Limiting

A naive in-memory rate limiter (per-instance) is **insufficient** because:

- Azure L4 LB distributes TCP connections via round-robin across LB instances.
- A client sending 100 requests might hit LB-1 for 60 and LB-2 for 40.
- If each LB enforces `limit=100` independently, the client effectively gets `100 × N` (200 for 2 instances).
- The only correctness guarantee requires **shared state** across all LB instances.

### Constraints

- **No Redis** — the team explicitly ruled out external state stores.
- **No third-party rate-limiting services** — must use only existing infrastructure.
- **Mosquitto MQTT broker already exists** in the architecture for node lifecycle events.
- **Solution must handle LB instance count changes** without code modifications.

---

## 2. Goals and Non-Goals

### Goals

| Goal | Description |
|------|-------------|
| Per-client write rate limit | Default 100 writes/min per `clientId` |
| Per-client read rate limit | Default 500 reads/min per `clientId` |
| Global system-wide throughput cap | Default 5000 ops/sec across all clients |
| Write/read ratio enforcement | Writes ≤ 20% of reads (due to 3× fan-out) |
| Distributed enforcement | Quota exhaustion on any instance blocks on all |
| Configurable limits | External properties, no code changes required |
| Graceful degradation | Fail-open or fail-closed when sync is unavailable |
| Observability | Prometheus counter with `clientId`, `operation`, `reason` tags |
| Minimal latency impact | No synchronous network call on the request hot path |

### Non-Goals

| Non-Goal | Rationale |
|----------|-----------|
| Exact per-request accuracy | Small overshoot (5-10%) acceptable for rate limiting |
| Per-key rate limiting | Limits are per-client, not per cache key |
| Billing/metering precision | This is abuse protection, not a billing system |
| Dynamic limit changes at runtime | Requires restart (acceptable for current scale) |
| Rate limiting internal node-to-node traffic | Only client-facing requests are limited |

---

## 3. High-Level Architecture Overview

```
                    ┌─────────────────────────────────┐
                    │        Client Applications       │
                    └────────────────┬────────────────┘
                                     │ HTTP
                                     ▼
                    ┌─────────────────────────────────┐
                    │       Azure L4 Load Balancer     │
                    │     (TCP round-robin, no logic)  │
                    └───────┬────────────┬────────────┘
                            │            │
                   ┌────────▼──┐    ┌────▼───────┐
                   │   LB-1    │    │   LB-2     │
                   │  :8080    │    │  :8080     │
                   │           │    │            │
                   │ ┌───────┐ │    │ ┌───────┐  │
                   │ │RateLimit│ │    │ │RateLimit│ │
                   │ │Intercept│ │    │ │Intercept│ │
                   │ └───┬───┘ │    │ └───┬───┘  │
                   │     │     │    │     │      │
                   │ ┌───▼───┐ │    │ ┌───▼───┐  │
                   │ │Distrib.│ │    │ │Distrib.│ │
                   │ │RateLimit│ │    │ │RateLimit│ │
                   │ │Service │ │    │ │Service │  │
                   │ └───┬───┘ │    │ └───┬───┘  │
                   │     │     │    │     │      │
                   │ ┌───▼───┐ │    │ ┌───▼───┐  │
                   │ │RateLimit│ │    │ │RateLimit│ │
                   │ │ Store  │ │    │ │ Store  │  │
                   │ └───┬───┘ │    │ └───┬───┘  │
                   │     │     │    │     │      │
                   │ ┌───▼───┐ │    │ ┌───▼───┐  │
                   │ │  Sync  │ │    │ │  Sync  │ │
                   │ │Pub/Sub │ │    │ │Pub/Sub │  │
                   │ └───┬───┘ │    │ └───┬───┘  │
                   └─────┼─────┘    └─────┼──────┘
                         │                │
                         ▼                ▼
                    ┌─────────────────────────────────┐
                    │        Mosquitto MQTT Broker     │
                    │    Topic: rate-limit-sync        │
                    │         (QoS 0)                  │
                    └─────────────────────────────────┘
```

### Component Responsibilities

| Component | Class | Responsibility |
|-----------|-------|----------------|
| Interceptor | `RateLimitInterceptor` | Extracts `clientId` + operation from URL, gates request |
| Decision Engine | `DistributedRateLimitService` | Aggregates local + peer counts, returns allow/reject |
| Counter Store | `RateLimitStore` | Holds per-client sliding window counters + peer state |
| Algorithm | `SlidingWindowCounter` | Implements weighted window formula |
| Publisher | `RateLimitSyncPublisher` | Broadcasts local counters to MQTT every 500ms |
| Subscriber | `RateLimitSyncListener` | Receives peer counts, updates store |
| Config | `RateLimitProperties` | Loads all limits from `application.properties` |
| Metrics | `RateLimitMetrics` | Prometheus counter for rejections |

---

## 4. End-to-End Request Lifecycle

### Happy Path (Request Allowed)

```
1. Client sends: PUT /cache/acme/space1/key1
2. Azure L4 LB routes TCP connection to LB-2
3. Tomcat accepts request on LB-2:8080
4. Spring DispatcherServlet invokes HandlerInterceptor chain
5. RateLimitInterceptor.preHandle() fires:
   a. Parses URL → clientId="acme", operation=WRITE
   b. Checks MQTT sync health → both publisher & listener connected
   c. Calls DistributedRateLimitService.checkRateLimit("acme", WRITE)
6. DistributedRateLimitService:
   a. Checks global cap: localGlobal + peerGlobal < 5000 → OK
   b. Checks per-client write: localWrite("acme") + peerWrite("acme") < 100 → OK
   c. Increments localWriteCounter("acme") and globalCounter
   d. Returns RateLimitDecision.allow()
7. Interceptor returns true → request proceeds to LoadBalancerController
8. Controller routes to cache nodes via consistent hashing + quorum write
9. Response returned to client (201 Created or 200 OK)
```

### Rejection Path

```
1-5. Same as above
6. DistributedRateLimitService:
   a. Checks per-client write: localWrite("acme") + peerWrite("acme") = 102 ≥ 100
   b. Calculates retryAfter = seconds until current window expires
   c. Calls RateLimitMetrics.recordRejection("acme", WRITE, "per_client")
   d. Returns RateLimitDecision.reject("acme", WRITE, "per_client", 45)
7. Interceptor:
   a. Sets response status 429
   b. Sets header Retry-After: 45
   c. Writes JSON error body
   d. Returns false → request never reaches controller
```

---

## 5. Algorithm Selection: Sliding Window Counter

### How It Works

The sliding window counter maintains **two counters** per tracked entity:

- `previousCount` — total requests in the **previous** time window
- `currentCount` — total requests in the **current** (ongoing) time window

The **weighted estimate** of the rolling request count is:

```
elapsedRatio = (currentTime - currentWindowStart) / windowSize
weightedCount = currentCount + previousCount × (1 - elapsedRatio)
```

### Concrete Example

```
Limit: 100 writes/min for clientId "acme"
Window size: 60 seconds

Previous window (14:00:00 – 14:01:00): 70 writes
Current window  (14:01:00 – 14:02:00): 20 writes so far
Current time: 14:01:18 (30% into the current window)

elapsedRatio = 18/60 = 0.30
weightedCount = 20 + 70 × (1 - 0.30) = 20 + 49 = 69

69 < 100 → ALLOW
```

As time advances within the window, the previous window's contribution **decays linearly**, smoothly transitioning between windows without boundary spikes.

### Window Rollover Mechanism

```java
private void rolloverIfNeeded() {
    long elapsed = now - windowStart;
    if (elapsed >= windowSize) {
        long windowsPassed = elapsed / windowSize;
        if (windowsPassed == 1) {
            previousCount = currentCount;  // slide forward
        } else {
            previousCount = 0;  // too much time passed, both expired
        }
        currentCount = 0;
        windowStart = windowStart + (windowsPassed * windowSize);
    }
}
```

### Algorithm Comparison

| Algorithm | Accuracy | Memory | Sync Complexity | Burst Handling | Selected? |
|-----------|----------|--------|-----------------|----------------|-----------|
| **Sliding Window Counter** | ~97% | 2 longs per entity | Trivial (broadcast 2 numbers) | Smooth decay | ✅ Yes |
| Token Bucket | Exact | Tokens + refill timestamp | Complex (sync refill state) | Allows configurable burst | ❌ |
| Fixed Window Counter | Poor at boundaries | 1 long per entity | Trivial | 2× burst at window edges | ❌ |
| Sliding Window Log | 100% exact | O(requests) per entity | Impractical (sync all timestamps) | Perfect | ❌ |
| Leaky Bucket | Exact output rate | Queue depth + drain rate | Complex | Smooths all traffic | ❌ |

### Why Sliding Window Counter Won

1. **Sync-friendly** — broadcasting two integers (prevCount + currCount) per client is minimal payload. Token Bucket requires syncing floating-point token counts and last-refill timestamps, which drift across instances.

2. **No boundary burst** — Fixed Window allows 2× the limit at window boundaries (100 requests at second 59 + 100 at second 61 = 200 in 2 seconds). Sliding Window's weighted decay eliminates this.

3. **Constant memory** — Only 2 longs per clientId per operation type, regardless of traffic volume. Sliding Window Log stores every timestamp and grows linearly with request rate.

4. **Good enough accuracy** — The approximation error is bounded and small. For a 60-second window, worst-case error is ±5% compared to a true sliding window, which is acceptable for rate limiting (abuse protection, not billing).

5. **No queue management** — Leaky Bucket requires managing a queue and drain rate, which adds complexity that provides no value for a binary allow/reject decision.

### Fairness and Burst Handling

- **Fairness**: Each `clientId` gets an independent counter. One client's usage never affects another's quota.
- **Burst tolerance**: The algorithm inherently allows short bursts within a window as long as the weighted estimate stays under the limit. A client that was idle in the previous window effectively has more capacity early in the current window (since `previousCount × (1 - elapsed)` = 0).
- **Write/Read fairness**: Writes are capped at 20% of reads (100 vs 500) explicitly via configuration, reflecting the 3× fan-out amplification cost.

---

## 6. Rate Limit Enforcement Model

### Three-Layer Check

Every request passes through three sequential checks:

```
┌─────────────────────────────────────────────────────┐
│ Layer 1: Global Cap (5000 ops/sec)                  │
│   Window: 1 second                                   │
│   Scope: ALL clients, ALL operations                 │
│   Purpose: Protect entire system from overload       │
├─────────────────────────────────────────────────────┤
│ Layer 2: Per-Client Operation Limit                  │
│   Window: 60 seconds                                 │
│   Scope: Single clientId + operation type            │
│   Limits: 100 writes/min OR 500 reads/min           │
│   Purpose: Prevent single tenant from abusing quota  │
├─────────────────────────────────────────────────────┤
│ Layer 3: Increment Counters (if allowed)             │
│   Increments: per-client counter + global counter    │
│   Purpose: Track usage for future decisions          │
└─────────────────────────────────────────────────────┘
```

The order is deliberate — global check is **cheapest** (single counter comparison) and fires first. If global is exceeded, we skip the more expensive per-client aggregation.

### Local vs. Distributed Counter Aggregation

For each check, the service computes:

```
totalCount = localWeightedCount + Σ(peerWeightedCounts)
```

Where `peerWeightedCounts` are computed from the last received MQTT sync payload:

```java
// For each peer:
double elapsedRatio = (now - peerWindowStart) / windowSize;
peerWeighted = peerCurrCount + peerPrevCount × (1 - elapsedRatio);

// Total:
globalEstimate = myWeightedCount + peer1Weighted + peer2Weighted;
```

### Counter Isolation

```
RateLimitStore
├── readCounters:  ConcurrentHashMap<clientId, SlidingWindowCounter>  (60s window)
├── writeCounters: ConcurrentHashMap<clientId, SlidingWindowCounter>  (60s window)
├── globalCounter: SlidingWindowCounter                                (1s window)
└── peerStates:    ConcurrentHashMap<instanceId, PeerState>
```

Each `clientId` is fully isolated — counter maps are independent. The global counter tracks **all** operations regardless of client or type.

---

## 7. Distributed Synchronization Strategy

### Why MQTT

| Consideration | MQTT | Alternatives Considered |
|---------------|------|-------------------------|
| Already in architecture | ✅ Mosquitto exists for node-events | Redis (rejected), custom UDP (more code) |
| Pub/sub fan-out | ✅ Built-in topic broadcast | Would need to implement manually with UDP |
| Reliability | QoS 0 sufficient (best-effort) | Custom UDP is also best-effort |
| Operational overhead | Zero — existing broker | Redis adds infra, monitoring, failure modes |
| Latency | Sub-millisecond within same VNet | Comparable to UDP |
| Message ordering | Not needed (idempotent merge) | N/A |

### Synchronization Flow

```
Every 500ms (configurable via rate-limit.sync-interval-ms):

LB-1 ──publish──►  Mosquitto  ──deliver──► LB-2 (stores as peerState["lb-1"])
                   (topic:                  
                    rate-limit-sync)        ──deliver──► LB-1 (ignores own msg)

LB-2 ──publish──►  Mosquitto  ──deliver──► LB-1 (stores as peerState["lb-2"])
                                           ──deliver──► LB-2 (ignores own msg)
```

### RateLimitSyncPublisher

**Trigger:** `@Scheduled(fixedDelayString = "${rate-limit.sync-interval-ms:500}")`

**What it publishes:**

```json
{
  "instanceId": "lb-1",
  "timestamp": 1716393600500,
  "perClientWindowStart": 1716393600000,
  "globalWindowStart": 1716393600000,
  "perClient": {
    "acme": {
      "readPrevCount": 40,
      "readCurrCount": 12,
      "writePrevCount": 20,
      "writeCurrCount": 5
    },
    "beta": {
      "readPrevCount": 10,
      "readCurrCount": 3,
      "writePrevCount": 0,
      "writeCurrCount": 1
    }
  },
  "globalPrevCount": 300,
  "globalCurrCount": 85
}
```

**Design decisions:**
- **QoS 0** — rate-limit sync is best-effort. Missing one message means stale data for 500ms, which is acceptable. QoS 1 would add ACK overhead on every 500ms publish.
- **Not retained** — old messages are useless after 500ms; fresh data will arrive shortly.
- **Full snapshot** — publishes all tracked clients, not deltas. This makes the receiver stateless (no need to reconstruct from incremental updates).

### RateLimitSyncListener

**Receives:** All messages on `rate-limit-sync` topic.

**Processing:**

1. Deserialize JSON → `RateLimitSyncPayload`
2. Check `instanceId` — if matches own ID, discard (self-echo)
3. Construct `PeerState` object with timestamp + counters
4. Store in `rateLimitStore.peerStates[instanceId]`

**Stale peer detection:** A `@Scheduled` task runs every 10 seconds and removes any peer whose last timestamp is older than `peerStaleThresholdMs` (default 10s). This handles:
- LB instance crashes
- Network partitions
- Instance scale-down

### Eventual Consistency Model

This is an **eventually consistent** system with the following guarantees:

| Property | Guarantee |
|----------|-----------|
| Consistency window | ≤ `syncIntervalMs` (500ms default) |
| Worst-case overshoot | `(N-1) × requests_in_sync_interval` |
| Convergence | Within 1 sync interval after burst ends |
| Partition behavior | Each LB falls back to local-only enforcement |

**Acceptable overshoot calculation:**

```
With 2 LBs, 500ms sync, and 100 writes/min limit:
Max writes in 500ms ≈ 100/60 × 0.5 ≈ 0.83 per instance

Worst-case overshoot = (2-1) × 0.83 ≈ 1 extra write per sync interval
```

For realistic burst scenarios (client sends 50 requests in 100ms):
```
Each LB gets ~25 requests (round-robin)
LB-1 sees: local=25, peer=0 (stale), total=25 → allows all
LB-2 sees: local=25, peer=0 (stale), total=25 → allows all
Actual total: 50 (within limit of 100)

Next sync (500ms later): both LBs see accurate picture
```

The system only undershoots enforcement when **the global rate is exhausted precisely during a sync gap with simultaneous bursts** — a narrow edge case that produces acceptable overshoot for abuse protection.

---

## 8. Concurrency and Thread-Safety

### Thread Model

```
Threads accessing rate-limit state:
├── Tomcat HTTP threads (100-400 concurrent) → read/write SlidingWindowCounter
├── Scheduled sync publisher (1 thread)       → read all counters
├── MQTT callback thread (1 thread)           → write peerStates map
└── Stale cleanup scheduler (1 thread)        → remove from peerStates map
```

### Thread-Safety Strategy

| Data Structure | Concurrency Mechanism | Why |
|--------|----------------------|-----|
| `SlidingWindowCounter.currentCount` | `AtomicLong` | Lock-free increment on hot path |
| `SlidingWindowCounter.previousCount` | `AtomicLong` | Rollover is infrequent, CAS sufficient |
| `SlidingWindowCounter.currentWindowStart` | `AtomicLong` with `compareAndSet` | Only one thread wins the rollover race |
| `readCounters` / `writeCounters` | `ConcurrentHashMap.computeIfAbsent` | Safe lazy initialization |
| `peerStates` | `ConcurrentHashMap.put` / `entrySet().removeIf()` | Single writer (MQTT thread), multiple readers |

### Rollover Race Condition

The `rolloverIfNeeded()` method uses `compareAndSet` on `currentWindowStart`:

```java
if (currentWindowStart.compareAndSet(windowStart, newWindowStart)) {
    previousCount.set(currentCount.get());
    currentCount.set(0);
}
```

If two threads detect rollover simultaneously, only one wins the CAS. The loser re-reads the (now-updated) `currentWindowStart` on its next call and proceeds normally. Brief inconsistency during the atomic swap (previousCount set but currentCount not yet zeroed) produces at most 1-2 extra counts — negligible for rate limiting.

---

## 9. Failure Scenarios and Fallback Behavior

### MQTT Broker Unavailable

| Mode | Behavior | Configuration |
|------|----------|---------------|
| **Fail-Open** | Allow all requests, log warning with correlation ID | `rate-limit.fail-open=true` |
| **Fail-Closed** | Return 503 Service Unavailable | `rate-limit.fail-open=false` |

Detection: `RateLimitInterceptor` checks `syncPublisher.isConnected() && syncListener.isConnected()` before every rate-limit decision.

### LB Instance Crash

When an LB instance crashes:
1. Its MQTT publisher stops broadcasting.
2. Other LBs continue using stale peer data for up to `peerStaleThresholdMs` (10s).
3. After 10s, stale cleanup removes the dead peer's counters.
4. Remaining LBs enforce based only on their own local + surviving peer counts.
5. **Effect:** For 10 seconds, the system slightly over-counts (includes dead peer's last-known counts). This is conservative — it may reject valid requests rather than over-admit.

### Network Partition (LB ↔ MQTT)

- Partitioned LB cannot publish → peers see its data go stale → remove after 10s.
- Partitioned LB cannot receive → uses only local counts → effectively enforces `limit` locally (more restrictive than necessary).
- **Post-healing:** Next sync restores full aggregate view within 500ms.

### Clock Skew Between Instances

The sliding window formula uses **each instance's local clock** for its own counters. Peer data includes a `windowStart` timestamp from the peer's clock. Minor clock skew (< 1s) affects only the `elapsedRatio` calculation on peer data, causing ±2-3% accuracy variation — negligible.

---

## 10. Scalability Considerations

### Adding More LB Instances

| Concern | Behavior |
|---------|----------|
| Configuration | Set `rate-limit.instance-count` env var (used only for fail-closed fallback) |
| MQTT sync | New instance auto-subscribes and publishes; peers discover it via messages |
| No coordination needed | Each LB independently aggregates whoever it hears from |
| Gradual discovery | New instance starts with no peer data → conservative (local-only) → gains peers within 500ms |

### MQTT Broker Load

| LB Instances | Messages/sec at 500ms interval | Payload Size (100 clients) |
|--------------|-------------------------------|---------------------------|
| 2 | 4 msg/sec | ~2 KB each |
| 3 | 6 msg/sec | ~2 KB each |
| 5 | 10 msg/sec | ~2 KB each |
| 10 | 20 msg/sec | ~2 KB each |

Mosquitto handles **100K+ messages/sec**. Rate-limit sync is 0.01% of its capacity even at 10 instances.

### Memory Footprint

Per LB instance:

```
Per clientId:
  2 SlidingWindowCounters (read + write) × 3 AtomicLongs each = 48 bytes
  
Per peer:
  1 PeerState object + Map of ClientCounters = ~100 bytes + 32 bytes/client

For 1000 active clients, 2 peers:
  Local: 1000 × 48 bytes = 48 KB
  Peer state: 2 × (100 + 1000 × 32) = 64 KB
  Total: ~112 KB
```

Memory is negligible. Counters for inactive clients are never cleaned up (they rollover to 0 naturally). For extreme multi-tenancy (100K+ clients), a periodic eviction of zero-count counters could be added.

---

## 11. Monitoring and Observability

### Prometheus Metrics

**Counter: `lb_rate_limit_exceeded_total`**

| Tag | Values | Description |
|-----|--------|-------------|
| `clientId` | Any tenant ID | Which client was rejected |
| `operation` | `read`, `write` | Operation type |
| `reason` | `per_client`, `global_cap` | Why it was rejected |

**Example queries:**

```promql
# Total rejections per client (last 5 min)
sum(rate(lb_rate_limit_exceeded_total[5m])) by (clientId)

# Write rejections vs read rejections
sum(rate(lb_rate_limit_exceeded_total{operation="write"}[5m]))
sum(rate(lb_rate_limit_exceeded_total{operation="read"}[5m]))

# Global cap hits (system overload indicator)
sum(rate(lb_rate_limit_exceeded_total{reason="global_cap"}[5m]))
```

### Log Events

| Level | Event | Details |
|-------|-------|---------|
| WARN | Per-client limit exceeded | `clientId`, `operation`, `totalCount`, `limit` |
| WARN | Global cap exceeded | `totalCount`, `limit` |
| WARN | MQTT unavailable (fail-open) | `clientId`, `path` |
| ERROR | MQTT unavailable (fail-closed) | `clientId` |
| WARN | Rate-limited response sent | `clientId`, `operation`, `reason` |
| WARN | Stale peer removed | `instanceId` |
| TRACE | Sync published | Number of clients tracked |
| TRACE | Sync received | Peer `instanceId`, client count |

### Health Indicators

Rate-limit sync health can be observed via:
- `RateLimitSyncPublisher.isConnected()` — MQTT publish channel alive
- `RateLimitSyncListener.isConnected()` — MQTT subscribe channel alive
- Presence of peer states in store — at least `instanceCount - 1` peers expected

---

## 12. Configuration Strategy

### Properties

```properties
# Rate Limiting — Distributed via MQTT sync (Sliding Window Counter)
rate-limit.instance-id=${HOSTNAME:lb-1}
rate-limit.instance-count=${RATE_LIMIT_INSTANCE_COUNT:2}
rate-limit.write-requests-per-minute=100
rate-limit.read-requests-per-minute=500
rate-limit.global-requests-per-second=5000
rate-limit.fail-open=true
rate-limit.sync-interval-ms=500
rate-limit.threshold-broadcast-percent=80
rate-limit.peer-stale-threshold-ms=10000
mqtt.topic.rate-limit-sync=rate-limit-sync
```

### Property Binding

`RateLimitProperties` uses `@ConfigurationProperties(prefix = "rate-limit")` with Spring Boot's relaxed binding. Properties can be overridden via:

1. `application.properties` (defaults)
2. Environment variables (e.g., `RATE_LIMIT_WRITE_REQUESTS_PER_MINUTE=200`)
3. Docker Compose environment section
4. Azure App Configuration (if integrated)

### Instance Identity

Each LB instance **must** have a unique `rate-limit.instance-id`. This is achieved via:

```properties
rate-limit.instance-id=${HOSTNAME:lb-1}
```

- In Docker Compose: each container has a unique hostname automatically.
- In Azure VMs: `HOSTNAME` env var is set to the VM name.
- Fallback: defaults to `lb-1` for local development.

### AC5 Compliance (Write ≤ 20% of Read)

```
Default: writeRequestsPerMinute=100, readRequestsPerMinute=500
Ratio: 100/500 = 0.20 = 20% ✓
```

This is enforced by configuration convention. The `RateLimitPropertiesTest` validates this invariant.

---

## 13. Request Interception Flow

### RateLimitInterceptor

Registered as a Spring MVC `HandlerInterceptor` via `RateLimitWebConfig`:

```java
registry.addInterceptor(rateLimitInterceptor)
        .addPathPatterns("/cache/**");
```

### URL Pattern Matching

```
Path: /cache/{clientId}/{cacheSpace}/{key}
Segments: ["", "cache", clientId, cacheSpace, key]
Index:      0     1        2          3        4

Extraction: clientId = segments[2]
```

### Exclusions

| Path | Action | Reason |
|------|--------|--------|
| `/cache/registered-nodes` | Pass through | Admin/monitoring endpoint |
| Paths with < 5 segments | Pass through | Not valid cache operations |
| Non-cache paths (`/actuator/*`) | Never intercepted | `addPathPatterns("/cache/**")` excludes them |
| Methods other than GET/PUT/POST/DELETE | Pass through | Only cache operations are limited |

### Operation Type Resolution

```java
switch (method.toUpperCase()) {
    case "PUT", "POST", "DELETE" → WRITE
    case "GET" → READ
    default → null (pass through)
}
```

### 429 Response Format

```json
{
  "status": 429,
  "error": "Too Many Requests",
  "message": "Rate limit exceeded for clientId=acme, reason=per_client",
  "retryAfter": 45
}
```

Headers:
```
HTTP/1.1 429 Too Many Requests
Retry-After: 45
Content-Type: application/json
```

### Retry-After Calculation

```java
long windowEnd = currentWindowStart + 60_000;  // end of current minute
long remainingMs = windowEnd - now;
long retryAfterSeconds = max(1, remainingMs / 1000);
```

This tells the client: "wait until the current rate-limit window resets." Clients that respect `Retry-After` will not send requests during this period, reducing unnecessary rejections.

---

## 14. Edge Cases

| Edge Case | Handling |
|-----------|----------|
| First request ever (no peer data) | Local counters start at 0, peer map is empty → total = 0 → allow |
| All peers stale simultaneously | Stale cleanup removes them → only local counts used → effectively `limit` per instance |
| LB restart mid-window | Counters reset to 0 → briefly more permissive until peers sync with the real cluster state |
| Clock rollback (NTP adjustment) | `currentWindowStart` may appear in the future → `elapsed < 0` → clamped to 0 via `Math.max(elapsedRatio, 0.0)` |
| Very long GC pause (> window size) | Rollover detects `windowsPassed > 1` → sets previousCount to 0 (both windows expired) |
| Client ID with special characters | URL-decoded by Spring before reaching interceptor → no issue |
| Rapid instance scale-up (5 new LBs join) | Each new LB starts conservative (local only) → gains peers within 500ms → no misconfiguration needed |
| MQTT message arrives with future timestamp | `elapsedRatio` calculation still works (may go slightly negative, clamped to 0) |
| Empty clientId in URL | Segments check `< 5` catches malformed URLs before extraction |

---

## 15. Performance Optimizations

| Optimization | Details | Impact |
|--------------|---------|--------|
| No synchronous network call on hot path | Rate-limit decision uses only in-memory data | 0 added latency on request path |
| AtomicLong for counters | Lock-free CAS operations | No thread contention at high throughput |
| ConcurrentHashMap.computeIfAbsent | Lazy counter creation, no locking for existing keys | Minimal overhead for known clients |
| Global check first | Cheapest check (1 counter) runs before expensive per-client aggregation | Fast rejection under global overload |
| QoS 0 for MQTT sync | No ACK/retry overhead on publish | Minimal broker and network load |
| Non-retained messages | Broker doesn't store/replay old sync data | Lower broker memory usage |
| Batch publish (all clients per message) | One MQTT publish per interval (not per client) | O(1) messages/interval regardless of client count |
| Stale cleanup on timer (not per-request) | Avoids iteration on every request | No per-request GC pressure |

### Latency Budget

```
RateLimitInterceptor overhead per request:
├── URL parsing + segment split:        ~0.001ms
├── GlobalCounter.getWeightedCount():   ~0.001ms (2 AtomicLong reads + arithmetic)
├── Peer global aggregation:            ~0.002ms (iterate 1-2 peers)
├── ClientCounter.getWeightedCount():   ~0.001ms
├── Peer client aggregation:            ~0.003ms (iterate 1-2 peers, map lookup)
├── Counter increment (if allowed):     ~0.001ms (AtomicLong.incrementAndGet)
└── Total added latency:                ~0.01ms (10 microseconds)
```

Compared to the existing quorum write latency target of 150ms, rate limiting adds **0.007%** overhead.

---

## 16. Challenges and Solutions

### Challenge 1: Overshoot Between Sync Intervals

**Problem:** Between MQTT syncs, each LB makes decisions on stale peer data. Simultaneous bursts can overshoot the limit.

**Solution:** 
- 500ms sync interval minimizes the window.
- For typical traffic patterns (not adversarial), overshoot is 1-5 extra requests.
- A `thresholdBroadcastPercent` configuration (80%) enables immediate broadcast when nearing the limit (future enhancement to trigger outside the regular schedule).
- Accepted as an architectural trade-off: no hot-path network call = small overshoot acceptable.

### Challenge 2: Instance Identity

**Problem:** Each LB must distinguish itself from peers to avoid counting its own MQTT messages.

**Solution:** `rate-limit.instance-id=${HOSTNAME:lb-1}` — leverages Docker/Azure hostname uniqueness. The listener explicitly checks `instanceId.equals(payload.getInstanceId())` and discards self-messages.

### Challenge 3: Window Alignment Across Instances

**Problem:** If LB-1 starts at T=0 and LB-2 starts at T=15s, their windows are misaligned.

**Solution:** Windows are aligned to absolute time: `windowStart = now - (now % windowSize)`. All instances using the same clock (within NTP precision) will have synchronized window boundaries. The formula `now - (now % 60000)` always aligns to the same minute mark (e.g., 14:01:00.000).

### Challenge 4: ConcurrentHashMap Memory Growth

**Problem:** Counters are created per `clientId` and never removed. Long-running instances could accumulate thousands of zero-count entries.

**Solution:** `SlidingWindowCounter` naturally rolls over to 0 after inactivity. The memory cost is 48 bytes per inactive client. For 10,000 historical clients, that's only 480 KB. Given JVM heap sizes of 512MB+, this is acceptable. A periodic eviction could be added if needed (see Future Improvements).

### Challenge 5: Testing MQTT Components

**Problem:** `RateLimitSyncPublisher` and `RateLimitSyncListener` depend on MQTT broker connectivity.

**Solution:** 
- Unit tests use Mockito mocks for `MqttPahoClientFactory` and `IMqttClient`.
- `@Value` fields are set via reflection in tests.
- Private `handleMessage()` is tested via reflection invocation.
- Integration tests (future) would use Testcontainers Mosquitto.

---

## 17. Future Improvements

| Improvement | Priority | Description |
|-------------|----------|-------------|
| Threshold-triggered immediate broadcast | High | When any client crosses 80% of limit, broadcast immediately instead of waiting for next scheduled cycle |
| Adaptive sync interval | Medium | Increase sync frequency when traffic is high, decrease when idle (save MQTT bandwidth at scale) |
| Per-client burst allowance | Medium | Allow brief bursts above limit (e.g., 120% for 5 seconds) before hard rejection |
| Counter eviction for inactive clients | Low | Remove counters with 0 activity for > 10 minutes to bound memory |
| Dynamic limit adjustment via Actuator endpoint | Medium | `POST /actuator/rate-limits {"clientId":"acme", "writeLimit": 200}` for live tuning |
| Integration test with Testcontainers | High | Spin up 2 LB instances + Mosquitto, verify cross-instance enforcement |
| Circuit breaker for MQTT sync | Low | If MQTT flaps repeatedly, stop retrying for a cooldown period |
| Weighted instance contribution | Medium | If one LB handles 70% of traffic (sticky sessions), weight its counts higher in aggregation |
| Rate limit dashboard in Grafana | Medium | Visualize `lb_rate_limit_exceeded_total` per-client heatmap and global cap utilization |
| Configurable per-client overrides | Medium | Allow specific high-priority clients to have higher limits via config map |

---

## Appendix A: File Inventory

```
load-balancer-service/src/main/java/com/epam/edgefabric/loadbalancer/
├── ratelimit/
│   ├── RateLimitProperties.java          @ConfigurationProperties
│   ├── SlidingWindowCounter.java         Core algorithm
│   ├── OperationType.java                Enum (READ/WRITE)
│   ├── RateLimitDecision.java            Allow/reject result
│   ├── RateLimitSyncPayload.java         MQTT message DTO
│   ├── RateLimitStore.java               In-memory counter store
│   ├── DistributedRateLimitService.java  Decision engine
│   ├── RateLimitMetrics.java             Prometheus counter
│   ├── RateLimitSyncPublisher.java       MQTT publisher (scheduled)
│   ├── RateLimitSyncListener.java        MQTT subscriber
│   └── RateLimitInterceptor.java         HTTP interceptor
├── config/
│   └── RateLimitWebConfig.java           Interceptor registration
└── LoadBalancerServiceApplication.java   (modified: added RateLimitProperties)

load-balancer-service/src/main/resources/
└── application.properties                (modified: added rate-limit.* properties)

load-balancer-service/src/test/java/com/epam/edgefabric/loadbalancer/ratelimit/
├── SlidingWindowCounterTest.java         5 tests
├── DistributedRateLimitServiceTest.java  9 tests
├── RateLimitInterceptorTest.java         8 tests
├── RateLimitStoreTest.java               9 tests
├── RateLimitSyncPublisherTest.java       4 tests
├── RateLimitSyncListenerTest.java        4 tests
└── RateLimitPropertiesTest.java          3 tests
                                          ─────────
                                          42 tests total
```

---

## Appendix B: Configuration Quick Reference

```properties
# Identity
rate-limit.instance-id=${HOSTNAME:lb-1}
rate-limit.instance-count=${RATE_LIMIT_INSTANCE_COUNT:2}

# Limits
rate-limit.write-requests-per-minute=100    # Per clientId
rate-limit.read-requests-per-minute=500     # Per clientId
rate-limit.global-requests-per-second=5000  # System-wide

# Behavior
rate-limit.fail-open=true                   # true=allow when MQTT down, false=503
rate-limit.sync-interval-ms=500             # MQTT broadcast frequency
rate-limit.threshold-broadcast-percent=80   # Immediate broadcast trigger
rate-limit.peer-stale-threshold-ms=10000    # Remove dead peer after 10s

# MQTT
mqtt.topic.rate-limit-sync=rate-limit-sync
```

