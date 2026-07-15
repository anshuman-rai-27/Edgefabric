# EdgeFabric Atlas — Architecture Overview

## What Is This Project
A **distributed in-memory caching system** deployed on Azure. Clients talk to a single load balancer, which routes requests to a cluster of cache nodes using consistent hashing with quorum-based replication. Nodes discover each other via a central service registry and detect failures peer-to-peer using the SWIM protocol.

## System Architecture

```
                         ┌─────────────────┐
                         │   Client / App   │
                         └────────┬─────────┘
                                  │ HTTP (PUT/GET /cache/{clientId}/{space}/{key})
                                  ▼
                         ┌─────────────────┐
                         │  Load Balancer   │ :8080
                         │  (consistent     │
                         │   hashing +      │
                         │   quorum R/W)    │
                         └───┬────┬────┬────┘
                    ┌────────┘    │    └────────┐
                    ▼            ▼             ▼         ← parallel quorum writes/reads
              ┌──────────┐ ┌──────────┐ ┌──────────┐
              │ Cache     │ │ Cache     │ │ Cache     │
              │ Node 1    │ │ Node 2    │ │ Node 3    │
              │ :8081     │ │ :8082     │ │ :8083     │
              │ UDP:9081  │ │ UDP:9082  │ │ UDP:9083  │
              └──┬──┬──┬──┘ └──┬──┬──┬──┘ └──┬──┬──┬──┘
                 │  │  │       │  │  │       │  │  │
                 │  │  └───────┼──┼──┼───────┘  │  │    ← SWIM UDP (ping/ack/ping-req)
                 │  └──────────┼──┘  └──────────┘  │
                 │             │                    │
                 ▼             ▼                    ▼
              ┌─────────────────────────────────────────┐
              │          Service Registry               │ :8090
              │  (in-memory node membership store)      │
              └─────────────────┬───────────────────────┘
                                │
                                ▼
                         ┌─────────────┐
                         │ MQTT Broker  │ :1883
                         │ (Mosquitto)  │
                         └─────────────┘
                                │
                    ┌───────────┘ (node-events topic)
                    ▼
              Load Balancer (subscriber)
```

## Communication Channels

| Channel | Protocol | Purpose |
|---|---|---|
| Client → Load Balancer | HTTP REST | Cache GET/PUT |
| Load Balancer → Cache Nodes | HTTP REST (same VNet) | Parallel quorum reads/writes |
| Cache Node → Service Registry | HTTP REST | Self-registration on startup, deregistration of dead peers |
| Service Registry → MQTT Broker | MQTT QoS 1 | Publishes `NODE_ADDED` / `NODE_REMOVED` events |
| MQTT Broker → Load Balancer | MQTT QoS 1 | Real-time node lifecycle notifications |
| Load Balancer → Service Registry | HTTP REST | Periodic polling (60s) as safety net for missed MQTT events |
| Cache Node ↔ Cache Node | UDP | SWIM protocol: ping, ack, ping-req with piggybacked gossip |
| Cache Node → Cache Node | HTTP REST | SWIM cluster join via seed nodes |

## Consistency Model

- **Replication factor**: 3 (configurable). Each key is written to 3 nodes on the consistent hash ring.
- **Quorum**: `W = R = ⌊N/2⌋ + 1 = 2`. Writes/reads succeed when 2 of 3 nodes respond.
- **Versioning**: Timestamp-based (`System.currentTimeMillis()`). Higher version wins.
- **Read repair**: After quorum read, stale replicas are asynchronously repaired in background.
- **Write conflict**: Same version + different content → last-writer-wins with CONFLICT logged.

## Module Dependency Graph

```
hashing-core                    ← pure Java, zero deps, hashing algorithms
    └── consistent-hashing-core ← virtual-node consistent hash ring
            └── load-balancer-service  ← Spring Boot HTTP proxy + quorum logic
                    ↕ (HTTP)
                cache-node-service     ← Spring Boot cache node + SWIM protocol
                    ↕ (HTTP)
                service-registry       ← Spring Boot node membership store + MQTT publisher
```

## Modules

| Module | Type | Port | Description |
|---|---|---|---|
| `hashing-core` | Library JAR | — | Pluggable hashing (MurmurHash3, MD5, SHA) |
| `consistent-hashing-core` | Library JAR | — | Virtual-node consistent hash ring |
| `load-balancer-service` | Spring Boot App | 8080 | HTTP proxy, consistent hashing routing, quorum R/W, read repair |
| `service-registry` | Spring Boot App | 8090 | In-memory node registry, MQTT event publisher, incarnation-based conflict resolution |
| `cache-node-service` | Spring Boot App | 8081+ | In-memory KV cache, LRU eviction, bucket-based TTL, SWIM failure detection |

> **Detailed context for each module is in its own `AGENTS.md` file:**
> - [`hashing-core/AGENTS.md`](hashing-core/AGENTS.md)
> - [`consistent-hashing-core/AGENTS.md`](consistent-hashing-core/AGENTS.md)
> - [`load-balancer-service/AGENTS.md`](load-balancer-service/AGENTS.md)
> - [`service-registry/AGENTS.md`](service-registry/AGENTS.md)
> - [`cache-node-service/AGENTS.md`](cache-node-service/AGENTS.md)
>
> **CI/CD pipeline, Azure VMs, ACR, and deployment process:**
> - [`DEPLOYMENT.md`](DEPLOYMENT.md)

## Tech Stack

| Concern | Technology |
|---|---|
| Language | Java 21 |
| Framework | Spring Boot 3.4.1 |
| Build | Maven multi-module (parent POM) |
| HTTP Client | Apache HttpClient 5 (connection pooling) |
| Messaging | MQTT via Eclipse Paho + Spring Integration MQTT |
| Failure Detection | Custom SWIM protocol (UDP + HTTP) |
| Hashing | MurmurHash3 (32-bit) |
| API Docs | springdoc-openapi (Swagger UI) |
| Testing | JUnit 5, Mockito, AssertJ, JaCoCo |
| Containerization | Docker Compose (Mosquitto + SR + LB + 3 cache nodes) |
| CI/CD | Jenkins (`Jenkinsfile`), GitLab, SonarQube |
| Cloud | Azure (same VNet deployment) |

## Docker Compose Topology

| Container | Image | Ports | Depends On |
|---|---|---|---|
| `mosquitto` | `eclipse-mosquitto:2` | 1883 | — |
| `service-registry` | `./service-registry` | 8090 | mosquitto (healthy) |
| `load-balancer` | `./load-balancer-service` | 8080 | mosquitto, service-registry (healthy) |
| `cache-node-1` | `./cache-node-service` | 8081, 9081/udp | service-registry (healthy) |
| `cache-node-2` | `./cache-node-service` | 8082, 9082/udp | service-registry, cache-node-1 (healthy) |
| `cache-node-3` | `./cache-node-service` | 8083, 9083/udp | service-registry, cache-node-1 (healthy) |

All containers on `edgefabric-network` (bridge). Health checks via `/actuator/health`.

## Startup Sequence

1. **Mosquitto** starts, becomes healthy.
2. **Service Registry** starts, connects to MQTT broker as publisher.
3. **Load Balancer** starts, subscribes to MQTT `node-events` topic, begins 60s polling of SR.
4. **Cache Node 1** starts, binds SWIM UDP socket, attempts seed join (alone → starts as first node), registers with SR via HTTP POST.
5. SR publishes `NODE_ADDED` to MQTT → LB receives event → adds node to hash ring.
6. **Cache Node 2 & 3** start, join cluster via seed (cache-node-1), register with SR → LB adds them to ring.
7. System is fully operational: LB routes to 3 nodes with quorum.

## Key Design Decisions

| Decision | Rationale |
|---|---|
| MurmurHash3 over SHA-256 | ~10× faster, sufficient distribution for consistent hashing (not cryptographic) |
| 100 virtual nodes per physical node | Balances load distribution vs memory/lookup cost |
| Quorum (majority) R/W | Strong consistency without full replication wait |
| Dual node discovery (MQTT + polling) | MQTT for real-time, polling as safety net for missed messages |
| SWIM over heartbeat flooding | O(N) bandwidth vs O(N²), scales better with cluster size |
| Lock-free LRU hot path | ConcurrentHashMap.compute() + buffered drain avoids write contention |
| Bucket-based TTL | O(1) register/expire, inspired by Kafka timing wheel |
| Incarnation numbers | Prevents stale SWIM gossip from overriding fresh state (standard SWIM protocol) |

## Observability

### SLO Targets

| Metric | Target |
|--------|--------|
| P99 read latency | < 100ms |
| P99 write latency | < 150ms |
| Quorum success rate | ≥ 99% |
| Error rate | < 1% |
| Cache hit rate | ≥ 70% |

Metrics exposed at `/actuator/prometheus`. Key timer: `lb_operation_duration_seconds` (tags: `step` — values: `quorum-read`, `quorum-write`, `read-repair`) and `lb_node_call_duration_seconds` (tags: `outcome` — values: `success`, `failure`, `timeout`).

Tracing toggle: `POST /actuator/tracing {"enabled": false}` disables MDC correlation ID injection at runtime without restart.

