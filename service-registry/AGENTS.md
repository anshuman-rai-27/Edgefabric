# service-registry — Module Context

## Purpose
Central **source of truth** for cache-node membership. Cache nodes self-register on startup; the LB polls this service and also receives real-time MQTT events. The SR is **stateless on disk** (in-memory store) — if it restarts, nodes must re-register.

## How It Fits in the System
```
cache-node-service (×N)  ──POST/DELETE──▸  [service-registry]  ──MQTT──▸  MQTT broker
                                                  ▲                           │
                                                  │                           ▼
load-balancer-service  ──GET (polling)────────────┘         load-balancer-service
                                                             (MQTT subscriber)
```
- Cache nodes call `POST /register` on startup, `DELETE /deregister` on shutdown.
- SR publishes `NODE_ADDED` / `NODE_REMOVED` events to the MQTT `node-events` topic.
- LB both polls SR every 60s **and** subscribes to MQTT for real-time updates.

## Package Layout
`com.epam.edgefabric.serviceregistry`

| Sub-package | Responsibility |
|---|---|
| `config` | `MqttConfig` (Paho client factory), `OpenApiConfig` (Swagger) |
| `controller` | `CacheNodeController` — REST API |
| `dto` | `CacheNodeRequest`, `CacheNodeResponse`, `NodeDeregistrationRequest` |
| `event` | `EventType` enum (`NODE_ADDED`, `NODE_REMOVED`), `NodeEvent` POJO |
| `exception` | `GlobalExceptionHandler` — validation, MQTT, generic errors |
| `model.cachenodemodel` | `CacheNodeRecord` — internal domain record |
| `repository` | `NodeRegistryRepository` interface + `InMemoryNodeRegistryRepository` |
| `service.cachenodeservice` | Registration logic, MQTT publishing, MQTT connection management |

---

## REST API

Base path: `/registry/nodes`

| Method | Path | Purpose | Response |
|---|---|---|---|
| `POST` | `/register` | Register a cache node | 201 + `Location` header (new), 200 (already exists / updated) |
| `DELETE` | `/deregister` | Batch deregister nodes | 200 + `{"removed": [...]}` |
| `GET` | `/registered-nodes` | List all active nodes | 200 + `CacheNodeResponse[]` |

### Validation (Jakarta Bean Validation)
- `CacheNodeRequest`: `nodeId` not blank, `host` not blank, `port` 1–65535 not null, `incarnation` ≥ 0.
- `NodeDeregistrationRequest`: `nodeId` not blank, `incarnation` optional.
- Validation failures → 400 with field-level error messages.

---

## Incarnation-Based Conflict Resolution

Every registration/deregistration carries an optional **incarnation** number (monotonically increasing, tied to node restarts in SWIM protocol).

### Registration (`NodeRegistryServiceImpl.registerNode`)
1. `putIfAbsent(nodeId, record)` — if new, publish `NODE_ADDED`, return `true`.
2. If existing has **higher** incarnation → reject as stale, return `false`.
3. If metadata changed (host/port) **or** incarnation bumped → overwrite with `put()`, publish `NODE_ADDED`.
4. Same metadata + same incarnation → silent no-op.

### Deregistration (`NodeRegistryServiceImpl.deregisterSingleNode`)
1. Look up current record. Unknown node → skip.
2. If request incarnation < current incarnation → reject as stale.
3. `remove(nodeId, currentRecord)` — **CAS operation** to handle concurrent updates. If record changed between read and remove → skip.
4. On success → publish `NODE_REMOVED`.

**Key design**: returns `false` for both "already registered" and "updated" — only fresh first-time registration returns `true` (drives 201 vs 200 in controller).

---

## Repository Layer

| Class | Detail |
|---|---|
| `NodeRegistryRepository` | Interface: `containsKey`, `put`, `putIfAbsent`, `get`, `remove` (by key), `remove` (CAS: key + expected record), `values` |
| `InMemoryNodeRegistryRepository` | `ConcurrentHashMap<String, CacheNodeRecord>` — fully thread-safe. No persistence. |

`CacheNodeRecord`: `nodeId`, `host`, `port` (Integer), `incarnation` (long). Lombok `@Builder`.

---

## MQTT Publishing

### `MqttConnectionManager`
- `@PostConstruct`: creates Paho client via `MqttPahoClientFactory`, connects with clientId `{config}-publisher`.
- `@PreDestroy`: graceful disconnect.
- Auto-reconnect enabled at Paho level (`setAutomaticReconnect(true)`).
- Exposes `getClient()` — may return `null` if initial connection failed.

### `MqttNodeEventPublisher` (implements `NodeEventPublisher`)
- Serializes `NodeEvent` to JSON via Jackson.
- Publishes to `node-events` topic at **QoS 1** (at-least-once).
- If client null or disconnected → event **dropped** with error log (no retry/queue).

### `NodeEvent` JSON payload (consumed by LB's `MqttSubscriberService`)
```json
{"eventType": "NODE_ADDED", "nodeId": "node-1", "host": "10.0.0.5", "port": 8081}
```

---

## Error Handling (`GlobalExceptionHandler`)

| Exception | HTTP Status | Response |
|---|---|---|
| `MethodArgumentNotValidException` | 400 | Field-level validation errors |
| `HttpMessageNotReadableException` | 400 | "Request body is missing or unreadable" |
| `MqttException` | 503 | "MQTT service is currently unavailable" |
| `Exception` (catch-all) | 500 | Generic error |

Response format: `Map` with keys `STATUS`, `ERROR`, `MESSAGE`, `TIMESTAMP`.

---

## Key Configuration Properties

| Property | Default | Purpose |
|---|---|---|
| `server.port` | 8090 | — |
| `mqtt.broker.url` | `tcp://localhost:1883` | MQTT broker (env: `MQTT_BROKER_URL`) |
| `mqtt.client.id` | `registry-service` | MQTT client ID prefix |
| `mqtt.topic.node-events` | `node-events` | Topic for node lifecycle events |
| `registry.heartbeat.suspect-threshold-ms` | 10000 | _(declared but not yet used — future SWIM protocol)_ |
| `registry.heartbeat.dead-threshold-ms` | 20000 | _(declared but not yet used)_ |
| `registry.heartbeat.check-interval-ms` | 5000 | _(declared but not yet used)_ |

> **Note**: The heartbeat properties exist in config but are **not wired** to any code yet. They are placeholders for planned SWIM protocol failure detection.

---

## Tests (7 test classes)

| Test Class | Style | Covers |
|---|---|---|
| `NodeRegistryServiceImplTest` | Unit (Mockito + real `InMemoryRepo`) | Register, duplicate, incarnation update, deregister, stale rejection, getAllNodes |
| `CacheNodeControllerTest` | `@WebMvcTest` (MockMvc) | All 3 endpoints, validation (blank fields, port bounds, null port), happy paths |
| `MqttNodeEventPublisherTest` | Unit (Mockito) | Publish success, null client, disconnected client, serialization failure |
| `MqttConnectionManagerTest` | Unit (Mockito) | Connect, connection failure, getClient, disconnect (connected + already disconnected) |
| `MqttConfigTest` | Unit | Factory bean creation |
| `GlobalExceptionHandlerTest` | Unit | Exception → response mapping |
| `ServiceRegistryApplicationTests` | Context load | — |

## Build
- Spring Boot app (web + actuator + validation + integration-mqtt).
- Runtime deps: Lombok, springdoc-openapi 2.5.0, Spring Integration MQTT.
- Test deps: Mockito 5.20.0, spring-boot-testcontainers (declared but not actively used).
- No database — purely in-memory.

