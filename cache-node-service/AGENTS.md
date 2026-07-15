# cache-node-service — Module Context

## Purpose
The actual **distributed cache node**. Each instance stores key-value data in memory, handles reads/writes from the load balancer, manages its own TTL/eviction, and participates in **SWIM protocol** for peer-to-peer failure detection. Multiple instances form the cache cluster.

## How It Fits in the System
```
load-balancer-service  ──GET/PUT──▸  [cache-node-service] (×N, same VNet)
                                          │
                                          ├── SWIM UDP (peer-to-peer failure detection)
                                          ├── HTTP /swim/join (cluster join via seeds)
                                          └── POST/DELETE to service-registry (self-register/deregister dead peers)
```

## Two Major Subsystems

This module contains **two independent subsystems** with separate package trees:

| Subsystem | Package root | Responsibility |
|---|---|---|
| **Cache Engine** | `cache_node_service.service.*`, `model.*`, `controller.*` | Key-value storage, LRU eviction, TTL, read/write policies |
| **SWIM Protocol** | `cache_node_service.swim.*` | Peer failure detection, gossip, membership, UDP transport |

They interact via Spring events (`MembershipEvent`) — SWIM detects dead nodes → `ServiceRegistryNotifier` deregisters them from SR.

---

## Cache Engine

### REST API (`CacheNodeController`)

Base path: `/cache`

| Method | Path | Purpose | Response |
|---|---|---|---|
| `GET` | `/{key}` | Read cached value | 200 + raw bytes + `X-Cache-Version` header, or 404 |
| `PUT` | `/{key}` | Write value | 201 (created), 200 (updated), 200 + `X-Idempotent` (duplicate), 409 (conflict) |

**Custom headers**: `X-Cache-Version` (version, long), `X-Expiration` (TTL ms), `Content-Type`.

### Write Flow (`CacheServiceImpl.write`)
1. `KeyValidator` checks key not blank.
2. `DefaultCacheWritePolicy.evaluate()` produces a `WriteDecision`:
   - **No existing** → `CREATED` (persist)
   - **Incoming version > existing** → `UPDATED` (persist)
   - **Same version, same content** → `IDEMPOTENT` (skip write)
   - **Incoming version < existing** → `IDEMPOTENT` (stale, skip)
   - **Same version, different content** → `CONFLICT` (last-writer-wins, persist with warning)
3. If `shouldPersist`: build `CacheEntry`, store it, register with eviction + TTL, publish WebSocket event.

### Read Flow (`CacheServiceImpl.read`)
1. `LazyExpiringReadPolicy`: fetches from store, checks expiration. If expired → **deletes on read** (lazy expiration) → returns empty.
2. On hit: `evictionStrategy.access(key)` — promotes in LRU.
3. On lazy-delete: `evictionStrategy.remove(key)`.

### Storage Layer
| Class | Role |
|---|---|
| `CacheStore` (interface) | `put`, `get`, `remove`, `getAll`, `containsKey`, `size` |
| `ConcurrentMapCacheStore` | `ConcurrentHashMap<String, CacheEntry>` wrapper |
| `CacheEntry` | Immutable (custom Builder). Fields: `key`, `value` (byte[]), `version`, `contentType`, `createdAt`, `ttl`, `expiresAt`. `estimatedSize()` for memory accounting. |

### LRU Eviction (`LRUEvictionStrategy`) — Performance-Critical

**Architecture**: Lock-free hot path + batched background drain.

| Component | Detail |
|---|---|
| `nodeIndex` | `ConcurrentHashMap<String, Node>` — key → doubly-linked-list node |
| `lruList` | `DoublyLinkedList` (head = MRU, tail = LRU). All ops O(1). |
| `currentSize` | `AtomicLong` — estimated total memory bytes |
| `evictionThreshold` | `heap × lru.eviction.ratio` (default 0.75) |

**Hot path** (`insert`): Uses `ConcurrentHashMap.compute()` for per-key atomicity (no global lock). Defers linked-list mutation to `insertBuffer` (ConcurrentLinkedQueue).

**Hot path** (`access`): Enqueues key to `accessBuffer`. No lock.

**Background drain** (`@Scheduled` every 20ms):
1. Drains `insertBuffer` → applies `addToHead` / `moveToHead` under single `listLock`.
2. Drains `accessBuffer` → promotes read keys.
3. Checks eviction threshold → walks from tail evicting expired entries.

**`remove`**: Acquires `listLock`. Checks `isInList()` guard to avoid corrupting list for nodes still in insertBuffer.

### TTL System (Bucket-Based)

| Class | Role |
|---|---|
| `TTLBucketManager` | Groups keys by expiration **second** (`ConcurrentMap<Long, Set<String>>`). O(1) register/unregister. `collectExpired()` sweeps all buckets ≤ current time. |
| `TTLService` | `@Scheduled(fixedRate=10000)` — calls `collectExpired()`, removes from store + eviction, publishes removal events. |
| `TTLRegistry` | Interface: `register(key, expiresAt)`, `unregister(key, expiresAt)` |

### Event Publishing (Conditional)
- `cache.websocket.enabled=true` → `WebSocketCacheEventPublisher` → sends delta/removal/snapshot to `/topic/cache`
- `cache.websocket.enabled=false` (default) → `NoOpCacheEventPublisher` → zero overhead

---

## SWIM Protocol

### Overview
Each cache node runs a SWIM-based failure detector that uses **UDP** for ping/ack/ping-req and **HTTP** for cluster join. Membership changes propagate via **piggybacked gossip** on SWIM messages.

### SWIM Models

| Class | Fields |
|---|---|
| `Member` | `nodeId`, `address`, `swimPort`, `httpPort`, `state` (MemberState), `incarnation`, `lastStateChange` |
| `MemberState` | `ALIVE(1)` → `SUSPECT(2)` → `DEAD(3)` → `LEFT(4)`. `overrides()` checks priority. `isActive()` = ALIVE or SUSPECT. `isRemoved()` = DEAD or LEFT. |
| `MemberUpdate` | Wire format for gossip. Convertible to/from `Member`. |
| `SwimMessage` | Types: `PING`, `ACK`, `PING_REQ`. Carries `sequenceNumber`, sender/target info, `List<MemberUpdate> piggyback`. |
| `JoinRequest/JoinResponse` | HTTP join handshake. Response carries full member list or rejection reason. |

### Key Components

| Component | Responsibility |
|---|---|
| `MembershipList` | Thread-safe membership table (`ConcurrentHashMap<nodeId, Member>`). `applyUpdate()` with SWIM override rules: higher incarnation wins, same incarnation + higher-priority state wins. Self-refutation: if suspected, bumps incarnation + broadcasts ALIVE. Round-robin `getNextProbeTarget()`. |
| `FailureDetector` | `@Scheduled` probe cycle: pick target → direct PING → on failure, indirect PING_REQ via `k` peers → on failure, mark SUSPECT + start suspicion timer → on timer expiry, mark DEAD. Handles startup seed join + **singleton rejoin** (isolated node re-attempts seeds after N cycles). |
| `SuspicionTimer` | `ConcurrentHashMap<nodeId, SuspicionEntry>`. Timeout = `suspicionMultiplier × log₂(clusterSize) × probeInterval`. `checkExpiredTimers()` called each probe cycle. |
| `PiggybackQueue` | Bounded-retransmit gossip. Each `MemberUpdate` transmitted up to `⌈log₂(N)⌉ + 1` times, prioritized by fewest transmits. Max entries per message scales with cluster size. |
| `MessageHandler` | Processes PING → reply ACK, ACK → complete pending future, PING_REQ → proxy probe. Applies piggybacked gossip updates. Manages `pendingAcks` map (`ConcurrentHashMap<seqNo, CompletableFuture>`). |
| `UdpTransport` | Binds `DatagramSocket`, runs `receiveLoop` on daemon thread. Resolves advertise address (explicit > bind hostname > auto-detect via routing trick). JSON codec with 1200-byte max packet size. |
| `MessageCodec` | Jackson JSON encode/decode for `SwimMessage`. Warns if payload > 1200 bytes. |
| `SwimController` | HTTP `POST /swim/join` — validates request, checks dead-node reclaim time, adds to membership, returns active member list. `GET /swim/members` + `GET /swim/status` for diagnostics. |

### SWIM Lifecycle
```
Startup → joinCluster(seeds) → FailureDetector.start() → probe cycle every 1s
  ↓
PING target → ACK? → success (ALIVE)
  ↓ (no ACK)
PING_REQ via k=3 indirect peers → any ACK? → success
  ↓ (no ACK)
Mark SUSPECT → start suspicion timer (multiplier × log₂N × interval)
  ↓ (timer expires)
Mark DEAD → gossip DEAD → ServiceRegistryNotifier.onMemberDead() → DELETE to SR
```

### Self-Refutation
When a node receives a SUSPECT update about itself, it increments incarnation + broadcasts ALIVE. `NodeRegistrationManager.onSelfRefuted()` re-registers with SR using new incarnation.

### Singleton Rejoin
If a node is isolated (self-only in membership) for `singletonRejoinTriggerCycles` consecutive probe cycles, it asynchronously re-attempts seed join (with cooldown to prevent storms).

---

## Service Registry Integration

| Class | Role |
|---|---|
| `NodeRegistrationManager` | On `ApplicationReadyEvent`: resolves host IP (auto-detects if localhost), registers with SR via POST with retry (max 10 attempts, configurable delay). On `SELF_REFUTED` event: re-registers with bumped incarnation. |
| `ServiceRegistryNotifier` | On `MEMBER_DEAD` event: sends DELETE to SR's `/deregister` endpoint with exponential backoff + jitter (max 3 attempts). |

---

## Key Configuration Properties

| Property | Default | Purpose |
|---|---|---|
| `server.port` | 8081 | HTTP port |
| `swim.node-id` | `node-1` | Unique node ID (env: `SWIM_NODE_ID`) |
| `swim.bind-address` | `0.0.0.0` | UDP bind (env: `SWIM_BIND_ADDRESS`) |
| `swim.advertise-address` | _(auto)_ | IP shared with peers (env: `SWIM_ADVERTISE_ADDRESS`) |
| `swim.swim-port` | 9081 | UDP port (env: `SWIM_SWIM_PORT`) |
| `swim.http-port` | 8081 | HTTP port for SWIM join (env: `SWIM_HTTP_PORT`) |
| `swim.seed-nodes[0..N]` | localhost:8081-8083 | Bootstrap seed URLs |
| `swim.probe-interval` | 1000 | ms between probe cycles |
| `swim.probe-timeout` | 500 | Direct ping timeout ms |
| `swim.indirect-probes` | 3 | Number of indirect probe peers |
| `swim.suspicion-multiplier` | 4 | Suspicion timeout multiplier |
| `swim.dead-node-reclaim-time` | 30000 | ms before dead node can rejoin |
| `swim.initial-probe-delay-ms` | 5000 | Grace period before first probe |
| `swim.singleton-rejoin-trigger-cycles` | 3 | Probe cycles alone before rejoin |
| `lru.eviction.ratio` | 0.75 | Heap fraction before eviction |
| `lru.maintenance.period.ms` | 20 | Buffer drain interval ms |
| `lru.max.drain` | 1000 | Max items per drain batch |
| `cache.eviction.policy` | LRU | Eviction strategy selector |
| `cache.websocket.enabled` | false | WebSocket event publishing toggle |
| `registry.url` | `http://localhost:8090/registry/nodes` | SR base URL |
| `registry.retry.max-attempts` | 3 | SR registration retries |

---

## Tests (~25 test classes)

| Test Class | Covers |
|---|---|
| **Cache Engine** | |
| `CacheNodeControllerTest` | GET/PUT endpoints, status codes, headers |
| `CacheServiceImplTest` | Read/write flows, policy delegation, eviction/TTL interaction |
| `DefaultCacheWritePolicyTest` | All WriteDecision outcomes (created, updated, idempotent, conflict) |
| `LazyExpiringReadPolicyTest` | Lazy expiration on read |
| `LRUEvictionStrategyTest` | Insert, access, eviction threshold, buffer drain, concurrent ops |
| `ConcurrentMapCacheStoreTest` | Store CRUD, null checks |
| `DoublyLinkedListTest` | Linked list ops |
| `ActiveExpirationTest` | TTL scheduled expiration |
| `WebSocketCacheEventPublisherTest` | Event publishing |
| `WriteDecisionTest`, `CacheEntryTest` | DTO/model coverage |
| `ServiceRegistryNotifierTest` | Dead node notification with retry |
| **SWIM Protocol** | |
| `FailureDetectorTest` | Probe cycle, direct/indirect probe, suspect/dead transitions |
| `MessageHandlerTest` | PING/ACK/PING_REQ handling, piggyback processing |
| `MembershipListTest` | Apply update rules, incarnation, self-refutation, probe target rotation |
| `SuspicionTimerTest` | Timer lifecycle, expiry calculation |
| `PiggybackQueueTest` | Enqueue, transmit limits, priority ordering |
| `UdpTransportTest` | Send/receive, address resolution |
| `MessageCodecTest` | JSON encode/decode, oversize warning |
| `SwimControllerTest` | Join validation, dead-node reclaim rejection |
| `SwimConfigTest` | Suspicion timeout calculation |
| `SwimModelCoverageTest` | Model serialization |

## Build
- Spring Boot app (web + actuator + thymeleaf + websocket).
- `@EnableScheduling` + `@EnableAsync` + `@EnableConfigurationProperties(SwimConfig)`.
- No external dependencies beyond Spring ecosystem + Lombok + springdoc-openapi.
- No database — purely in-memory cache with in-memory SWIM membership.

