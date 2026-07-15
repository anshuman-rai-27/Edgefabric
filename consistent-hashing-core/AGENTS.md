# consistent-hashing-core — Module Context

## Purpose
Implements a **virtual-node consistent hash ring** used by the load balancer to route cache keys to physical cache nodes. Sits between `hashing-core` (raw hashing) and `load-balancer-service` (HTTP routing).

## Dependency Chain
```
hashing-core → consistent-hashing-core → load-balancer-service
```

## Package
`com.epam.edgefabric.consistenthashing` — single flat package.

## Architecture

| Class / Interface | Role |
|---|---|
| `Node` | **public interface** — contract for anything placed on the ring. Methods: `getNodeId()` (unique ID), `getHashRingIdentifier()` (string hashed for ring placement, e.g. `host:port`). |
| `ConsistentHashRing<T extends Node>` | **public interface** — ring operations: `addNode`, `removeNode` (by ref or ID), `getNode(key)`, `getNodes(key, count)`, `getAllNodes`, `getAllNodeIds`, `isEmpty`, `getNodeCount`. |
| `ConsistentHashRingImpl<T extends Node>` | **public class** — the implementation (details below). |

## ConsistentHashRingImpl — Internal Design

### Data Structures
| Field | Type | Purpose |
|---|---|---|
| `hashRing` | `ConcurrentSkipListMap<Long, T>` | Sorted ring: virtual-hash → physical node. Enables `ceilingEntry`/`tailMap`/`headMap` for clockwise lookup. |
| `nodeVirtualHashes` | `ConcurrentHashMap<String, Set<Long>>` | nodeId → set of virtual hash positions. Enables O(v) removal of all virtual nodes. |

### Virtual Nodes
- Each physical node gets `virtualNodesPerNode` positions (tests use 100).
- Virtual key format: `{hashRingIdentifier}#{index}` (e.g. `host-n1:8080#0`).
- Hash values are stored as **unsigned longs** (`Integer.toUnsignedLong`) to avoid negative-key issues on the ring.

### Key Lookup (`getNode`)
1. Hash the key → unsigned long.
2. `ceilingEntry(keyHash)` — first node clockwise.
3. If null (past the largest hash), wrap to `firstEntry()`.

### Multi-Node Lookup (`getNodes`)
Returns up to `count` **distinct physical nodes** starting clockwise from the key's position. Walks `tailMap` then wraps into `headMap`. Used for replication/quorum reads.

### Thread Safety
- `addNode` and both `removeNode` overloads are **`synchronized`**.
- Read operations (`getNode`, `getNodes`, `getAllNodes`) are **not synchronized** — they rely on `ConcurrentSkipListMap`'s thread-safe reads, but may see stale state during concurrent mutations.

### Edge Cases
- `addNode` is **idempotent** — duplicate nodeId is silently ignored.
- `removeNode` of non-existent nodeId is a no-op.
- `getNode` on empty ring returns `null`.
- `getNodes` caps at available physical node count when `count` exceeds it.

## Downstream Consumers (in `load-balancer-service`)
| Class | How it uses the ring |
|---|---|
| `ConsistentHashStrategy` | `getNode(key)` — single-node routing for cache requests |
| `HashRingNodeQuery` | `getNodes(key, count)` — multi-node lookup for quorum |
| `NodeStateSyncService` | `addNode` / `removeNode` — keeps ring in sync with service registry |
| `HashRingEventListener` | `addNode` / `removeNode` — reacts to node up/down events |

## Tests (JUnit 5 + AssertJ)
Single test class `ConsistentHashRingImplTest` with an inner `TestNode` stub. Covers:
- Add (single, duplicate, multiple), remove (by ref, by ID, non-existent)
- Empty ring behavior, single-node always-returns, lookup consistency
- `getNodes` count logic, `getAllNodes` distinct, `getAllNodeIds`
- Count tracking across add/remove lifecycle

## Build
- Maven JAR (spring-boot-maven-plugin skipped).
- Runtime dep: `hashing-core`. Test deps: `junit-jupiter 5.10.0`, `assertj-core 3.24.2`.

