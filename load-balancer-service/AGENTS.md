# load-balancer-service — Module Context

## Purpose
Spring Boot HTTP proxy that sits in the **same Azure VNet** as the cache-node cluster. Clients hit this service; it uses **consistent hashing** to route reads/writes to the correct cache nodes, enforcing **quorum consistency** and performing **read-repair** for stale replicas.

## Dependency Chain
```
hashing-core → consistent-hashing-core → [load-balancer-service]
                                              ↕ REST (same VNet)
                                          cache-node-service (×N)
                                              ↕ REST
                                          service-registry
                                              ↕ MQTT
                                          MQTT broker
```

## Package Layout
`com.epam.edgefabric.loadbalancer`

| Sub-package | Responsibility |
|---|---|
| `config` | Spring beans: hash ring, strategy, MQTT, RestTemplate pool, async executors, Swagger |
| `controller` | REST API + global exception handler |
| `dto` | API response objects (`WriteResponse`, `ErrorResponse`, `RegisteredCacheNodeResponse`) |
| `event` | Spring `ApplicationEvent` types for node lifecycle & MQTT connection state |
| `exception` | Exception hierarchy: `CacheOperationException` → `CacheValidationException` / `ServiceUnavailableException` |
| `listener` | `HashRingEventListener` — reacts to node events, mutates the hash ring |
| `messaging` | MQTT subscriber — receives node up/down from broker, publishes Spring events |
| `model` | Domain: `CacheNode`, `StoredValue`, `CacheWriteResult`, `CacheHeaders` |
| `registry` | `NodeStateSyncService` — periodic + on-demand reconciliation with Service Registry |
| `service` | Core logic: load balancing, cache-node HTTP client, read repair, node queries |
| `strategy` | `NodeSelectionStrategy` interface + `ConsistentHashStrategy` impl |

---

## REST API

Base path: `/cache`

| Method | Path | Purpose |
|---|---|---|
| `PUT` | `/{clientId}/{cacheSpace}/{key}` | Write value. Accepts any content type as raw bytes. Optional `X-Expiration` header for custom TTL. Returns 201 (created) or 200 (updated). |
| `GET` | `/{clientId}/{cacheSpace}/{key}` | Read value. Returns raw bytes with original content type, or 404 on cache miss. |
| `GET` | `/registered-nodes` | List all cache nodes currently on the hash ring. |

**Key format**: `{clientId}:{cacheSpace}:{key}` (colon-delimited, assembled in controller).

**Error responses**: `GlobalExceptionHandler` maps `CacheValidationException` → 400, `ServiceUnavailableException` → 503, `CacheOperationException` → 500.

---

## Core Flow

### Write Path (`ConsistentHashLoadBalancer.write`)
1. Validate value (not null, ≤ 2 MB).
2. `NodeSelectionStrategy.selectNodes(key)` → N nodes from hash ring (default replication-factor = 3).
3. Stamp `version = System.currentTimeMillis()`, apply default TTL if none given.
4. **Parallel** `PUT` to all N nodes via `cacheNodeIOExecutor` thread pool, each with 3s timeout.
5. **Early quorum return**: `collectQuorumResults` unblocks as soon as `⌊N/2⌋ + 1` ACKs arrive. Remaining writes continue in background.
6. If quorum not met → `ServiceUnavailableException` (503).

### Read Path (`ConsistentHashLoadBalancer.read`)
1. `selectNodes(key)` → N nodes.
2. **Parallel** `GET` from all N nodes, 3s timeout each.
3. Require quorum (`⌊N/2⌋ + 1`) of **reachable** nodes (even if they return cache-miss).
4. Pick the response with the **highest version** (timestamp-based).
5. Trigger **async read repair** for any stale/missing replicas.
6. Return latest value, or `Optional.empty()` if all nodes returned miss.

---

## Node Discovery — Dual-Channel Design

The LB learns about cache nodes through **two independent channels**:

### 1. MQTT Real-time Events (`MqttSubscriberService`)
- Subscribes to `node-events` topic on startup (QoS 1).
- Parses `MqttNodeEventPayload` JSON → publishes Spring `NodeAddedEvent` / `NodeRemovedEvent`.
- **Reconnection**: exponential backoff (1s → 60s cap), max 10 attempts. On reconnect, triggers full SR sync.
- **Connection state events**: publishes `MqttConnectionStateEvent` (CONNECTED / DISCONNECTED / RECONNECTING).

### 2. Service Registry Polling (`NodeStateSyncService`)
- `@Scheduled` every 60s — calls `GET {SR_URL}/registry/nodes/registered-nodes`.
- Diffs SR snapshot vs current ring → publishes `NodeAddedEvent` for new nodes, `NodeRemovedEvent` for stale ones.
- Also invoked on-demand after MQTT reconnect (safety net for missed events).

### Event → Ring Mutation (`HashRingEventListener`)
- `@EventListener` for `NodeAddedEvent` → `consistentHashRing.addNode()`
- `@EventListener` for `NodeRemovedEvent` → `consistentHashRing.removeNode()`
- Single listener decouples all event sources from ring mutation.

---

## Read Repair (`ReadRepairService`)

Runs **asynchronously** after a quorum read detects version divergence.

| Mechanism | Detail |
|---|---|
| **Trigger** | Any node missing the key or holding an older version |
| **Deduplication** | `ConcurrentHashMap<nodeId::key, timestamp>` — skips if repaired within `dedup-window-ms` (default 60s) |
| **Double-check** | Before writing, reads current value from target node; skips if already up-to-date |
| **Pending queue** | Failed repairs queued as `PendingRepair` records with attempt counter |
| **Retry** | `@Scheduled` every 30s retries pending repairs (max 10 attempts, then gives up with WARN log) |
| **Cleanup** | `@Scheduled` every 60s evicts expired dedup entries |
| **Executor** | Dedicated `readRepairExecutor` thread pool (10-30 threads, queue 200) |

---

## HTTP Client (`RestCacheNodeClient`)

Talks to cache nodes via `RestTemplate` backed by **Apache HttpClient 5** connection pool.

| Setting | Default | Property |
|---|---|---|
| Max connections | 400 | `http.pool.max-total` |
| Max per route | 200 | `http.pool.max-per-route` |
| Connect timeout | 500 ms | `http.timeout.connect-ms` |
| Socket timeout | 2000 ms | `http.timeout.socket-ms` |
| Connection request timeout | 500 ms | `http.timeout.connection-request-ms` |

**URL pattern**: `http://{host}:{port}/cache/{key}`

**Custom headers**: `X-Cache-Version` (long), `X-Expiration` (TTL ms).

**Error handling**: 404 → `Optional.empty()` (cache miss, no throw). Other client errors → logged + empty. Connection failures → `RestClientException` **re-thrown** (needed for quorum counting).

---

## Thread Pools (`AsyncConfig`)

| Bean | Purpose | Core / Max / Queue |
|---|---|---|
| `cacheNodeIOExecutor` | Parallel reads + writes to cache nodes | 50 / 200 / 500 |
| `readRepairExecutor` | Async background read repairs | 10 / 30 / 200 |

---

## Key Configuration Properties

| Property | Default | Purpose |
|---|---|---|
| `consistent.hash.virtual-nodes` | 100 | Virtual nodes per physical node on hash ring |
| `consistent.hash.replication-factor` | 3 | Nodes to write/read per key |
| `cache.hashingAlgorithm` | MURMUR3 | Hash function (used in `ConsistentHashingConfig`) |
| `cache.default-ttl-ms` | 150000 | Default TTL stamped on writes |
| `service.registry.url` | `http://localhost:8090` | Service Registry base URL (env: `SERVICE_REGISTRY_URL`) |
| `mqtt.broker.url` | `tcp://localhost:1883` | MQTT broker (env: `MQTT_BROKER_URL`) |
| `mqtt.topic.node-events` | `node-events` | MQTT topic for node lifecycle |
| `server.port` | 8080 | — |

---

## Model Classes

| Class | Key Fields | Notes |
|---|---|---|
| `CacheNode` | `nodeId`, `host`, `port`, `baseUrl` | Implements `Node` (hash ring). `hashRingIdentifier` = `nodeId:host:port`. Equality by `nodeId`. |
| `StoredValue` | `data` (byte[]), `contentType`, `version` (long), `ttl` (Long) | Lombok `@Builder(toBuilder=true)`. `isOlderThan()` compares versions. |
| `CacheWriteResult` | enum: `CREATED`, `UPDATED` | — |
| `CacheHeaders` | `X-Cache-Version`, `X-Expiration` | Constants class for custom HTTP headers |

---

## Exception Hierarchy
```
CacheOperationException (RuntimeException)
├── CacheValidationException  → 400
└── ServiceUnavailableException → 503
```

## Tests (16 test classes, JUnit 5 + Mockito)

| Test Class | Covers |
|---|---|
| `ConsistentHashLoadBalancerTest` | Quorum write/read, parallel execution, failure scenarios |
| `RestCacheNodeClientTest` | HTTP interactions, header parsing, error handling |
| `ReadRepairServiceTest` | Dedup, retry, pending queue, cleanup |
| `HashRingEventListenerTest` | Event → ring add/remove |
| `NodeStateSyncServiceTest` | SR diff logic, event publishing |
| `MqttSubscriberServiceTest` | Message parsing, reconnection |
| `ConsistentHashStrategyTest` | Node selection delegation |
| `HashRingNodeQueryTest` | Registered nodes listing |
| `LoadBalancerControllerTest` | API endpoints, status codes |
| `MqttConfigTest`, `EventTests`, `ExceptionTests`, `CacheStateTest`, `CacheNodeTest`, `StoredValueTest`, `RegisteredCacheNodeResponseTest` | Unit coverage for configs, DTOs, models |

## Build
- Spring Boot app (web + actuator + integration-mqtt).
- Runtime deps: `consistent-hashing-core`, Apache HttpClient 5, Spring Integration MQTT, springdoc-openapi, Lombok.
- `@EnableScheduling` for periodic sync + read-repair retries.

