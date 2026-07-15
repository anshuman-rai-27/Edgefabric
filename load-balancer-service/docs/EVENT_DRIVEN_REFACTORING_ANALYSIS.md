# Load Balancer Service — Event-Driven Refactoring Analysis Report

| Field | Value |
|---|---|
| **Project** | EdgeFabric — Load Balancer Service |
| **Author** | EdgeFabric Engineering |
| **Date** | March 23, 2026 |
| **Version** | 1.0 |
| **Status** | Analysis Complete |
| **Scope** | Node State Management & Internal Event Flow |

---

## Table of Contents

1. [Executive Summary](#1-executive-summary)
2. [Current Architecture Overview](#2-current-architecture-overview)
3. [Design Pattern Selection](#3-design-pattern-selection)
4. [Identified Refactoring Areas](#4-identified-refactoring-areas)
5. [Feasibility Assessment](#5-feasibility-assessment)
6. [Impact Analysis](#6-impact-analysis)
7. [Implementation Plan](#7-implementation-plan)
8. [Affected Components](#8-affected-components)
9. [Conclusion](#9-conclusion)

---

## 1. Executive Summary

This report presents the findings of an architectural analysis conducted on the **load-balancer-service** module of the EdgeFabric platform. The objective was to evaluate whether the internal node state management and component communication can benefit from an event-driven refactoring, and if so, which design pattern best applies.

**Finding:** The service's internal communication relies on tightly coupled direct method calls between `MqttSubscriberService`, `NodeStateSyncService`, and `ConsistentHashService`. This coupling limits extensibility and violates the Open/Closed Principle.

**Recommended Design Pattern:** The **Observer Pattern**, implemented via Spring Framework's built-in `ApplicationEventPublisher` / `@EventListener` mechanism (a framework-native realization of the Observer and Mediator patterns combined).

**Recommendation:** Proceed with event-driven refactoring for node state management and MQTT connection lifecycle. No external dependencies are required.

---

## 2. Current Architecture Overview

### 2.1 Component Responsibilities

| Component | Responsibility | Current Pattern |
|---|---|---|
| `MqttSubscriberService` | Subscribes to MQTT `node-events` topic; receives `NODE_ADDED` / `NODE_REMOVED` events from the service-registry | Event-Driven (external, via MQTT) |
| `NodeStateSyncService` | Polls service-registry via REST (`/registry/nodes/registered-nodes`) to synchronize full node state | Request-Response (REST polling) |
| `ConsistentHashService` | Maintains the hash ring (`ConcurrentSkipListMap`); adds/removes nodes; resolves cache keys to target nodes | Imperative / Direct method invocation |
| `LoadBalancerImpl` | Handles cache read/write operations with quorum logic; delegates to cache nodes via REST | Request-Response |
| `ReadRepairService` | Asynchronously repairs stale replicas after reads; retries pending repairs on a scheduled interval | Async + Scheduled |

### 2.2 Current Node State Flow

```
┌────────────────────┐       MQTT        ┌───────────────────────┐   direct call   ┌──────────────────────────┐
│  Service Registry  │ ────────────────> │  MqttSubscriberService │ ──────────────> │  ConsistentHashService   │
└────────────────────┘                   └───────────────────────┘                  │  .addNode() / .removeNode│
                                                    │                               └──────────────────────────┘
                                                    │ direct call                              ▲
                                                    ▼                                          │
                                          ┌──────────────────────┐       direct call           │
                                          │ NodeStateSyncService  │ ───────────────────────────┘
                                          │  .syncNodes()         │
                                          └──────────────────────┘
```

**Key Observation:** External MQTT events arrive in an event-driven manner, but once inside the service boundary, communication degrades to tightly coupled direct method calls. There is no internal event bus. No component other than `ConsistentHashService` is notified when the hash ring topology changes.

---

## 3. Design Pattern Selection

### 3.1 Evaluated Patterns

| Pattern | Description | Applicability |
|---|---|---|
| **Observer Pattern** | Defines a one-to-many dependency where a subject notifies all registered observers of state changes. | **Best Fit** — Node state changes (subject) need to notify the hash ring and potentially future consumers (observers) without the publisher knowing about them. |
| **Mediator Pattern** | Centralizes complex communication between objects through a mediator object, reducing direct dependencies. | **Complementary** — Spring's `ApplicationEventPublisher` acts as the mediator, decoupling publishers from listeners. |
| **Publish-Subscribe Pattern** | A messaging pattern where senders (publishers) emit messages to a channel and receivers (subscribers) consume from it. | **Applicable** — This is the messaging-level view of the same solution. Spring events implement pub-sub within the application context. |
| **Command Pattern** | Encapsulates a request as an object, allowing parameterization and queuing. | **Partial** — Could model node add/remove as commands, but introduces unnecessary indirection for this use case. |
| **Chain of Responsibility** | Passes a request along a chain of handlers. | **Not Applicable** — There is no sequential handler chain; multiple independent consumers react to the same event. |

### 3.2 Selected Pattern: Observer Pattern (via Spring Application Events)

The **Observer Pattern** is the selected design pattern for this refactoring. Spring Framework provides a production-ready implementation through:

- **`ApplicationEventPublisher`** — The subject/publisher interface. Any Spring bean can inject it and call `publishEvent()`.
- **`@EventListener`** — The observer/subscriber annotation. Any Spring bean method annotated with `@EventListener` automatically subscribes to the specified event type.
- **`@Async` + `@EventListener`** — For asynchronous observer notification when non-blocking behavior is required.

**Rationale for Observer Pattern over alternatives:**

1. **One-to-many communication** — A single node state change must potentially notify multiple independent consumers (hash ring, future metrics, future circuit breaker).
2. **Loose coupling** — Publishers do not reference or know about subscribers. New subscribers can be added without modifying the publisher.
3. **Zero infrastructure cost** — Spring's `ApplicationEvent` dispatch is in-process, synchronous by default, with no serialization or network overhead.
4. **No additional dependencies** — The `spring-context` module (already on the classpath) provides the full implementation.

### 3.3 Pattern Application Diagram

```
                              ┌─────────────────────────────────┐
                              │   ApplicationEventPublisher     │
                              │         (Mediator)              │
                              └──────────┬──────────────────────┘
                                         │
           ┌─────────────────────────────┼──────────────────────────────┐
           │ publishEvent()              │ publishEvent()               │
           │                             │                              │
┌──────────┴────────────┐   ┌────────────┴──────────┐                   │
│ MqttSubscriberService │   │ NodeStateSyncService   │                  │
│     (Publisher)       │   │     (Publisher)        │                  │
└───────────────────────┘   └───────────────────────┘                   │
                                                                        │
                         NodeStateChangedEvent                          │
                                   │                                    │
              ┌────────────────────┼─────────────────────┐              │
              │                    │                      │              │
              ▼                    ▼                      ▼              │
   ┌─────────────────┐  ┌──────────────────┐  ┌──────────────────┐     │
   │ConsistentHash   │  │ Future: Metrics  │  │ Future: Circuit  │     │
   │  Service         │  │   Listener       │  │  Breaker Reset   │     │
   │ @EventListener  │  │ @EventListener   │  │ @EventListener   │     │
   └─────────────────┘  └──────────────────┘  └──────────────────┘     │
                                                                        │
                         MqttConnectionStateEvent ◄─────────────────────┘
                                   │
              ┌────────────────────┼─────────────────────┐
              │                    │                      │
              ▼                    ▼                      ▼
   ┌─────────────────┐  ┌──────────────────┐  ┌──────────────────┐
   │NodeStateSync    │  │ Future: Health   │  │ Future: Fallback │
   │  Service         │  │  Dashboard       │  │  Polling         │
   │ @EventListener  │  │ @EventListener   │  │ @EventListener   │
   └─────────────────┘  └──────────────────┘  └──────────────────┘
```

---

## 4. Identified Refactoring Areas

### 4.1 Area 1 — Node State Change Propagation (High Priority)

**Current Behavior:**  
`MqttSubscriberService.handleMessage()` directly calls `hashingService.addNode(node)` or `hashingService.removeNode(node)`. Similarly, `NodeStateSyncService.syncNodes()` directly calls the same methods on `ConsistentHashService`. No other component is aware of topology changes.

**Problem:**  
Adding any new consumer of node state changes (e.g., metrics emission, circuit breaker reset, connection pool warm-up) requires modifying the publisher classes — a violation of the Open/Closed Principle.

**Refactored Behavior:**  
Both `MqttSubscriberService` and `NodeStateSyncService` publish a `NodeStateChangedEvent` via `ApplicationEventPublisher`. `ConsistentHashService` subscribes to this event via `@EventListener` and updates the hash ring accordingly. Future consumers subscribe independently.

---

### 4.2 Area 2 — MQTT Connection Lifecycle (Medium Priority)

**Current Behavior:**  
`MqttSubscriberService` manages connection loss, exponential backoff reconnection, and post-reconnect state synchronization internally. No external component is aware of MQTT connectivity status.

**Problem:**  
Health monitoring, alerting systems, and fallback mechanisms (e.g., increased REST polling frequency when MQTT is unavailable) have no signal to react to.

**Refactored Behavior:**  
`MqttSubscriberService` publishes `MqttConnectionStateEvent` (with status: `CONNECTED`, `DISCONNECTED`, `RECONNECTING`) at each lifecycle transition. Interested components subscribe via `@EventListener`.

---

### 4.3 Area 3 — Read Repair Triggering (Low Priority)

**Current Behavior:**  
`LoadBalancerImpl.read()` directly invokes `readRepairService.repairIfNeeded()` after completing a quorum read. The repair itself executes asynchronously via `CompletableFuture.runAsync()`.

**Problem:**  
The `LoadBalancerImpl` read path has a hard compile-time dependency on `ReadRepairService`. Adding additional post-read actions (cache analytics, access-frequency tracking) requires modifying the read method.

**Refactored Behavior:**  
`LoadBalancerImpl` publishes a `CacheReadCompletedEvent` after each read. `ReadRepairService` and any future analytics components subscribe via `@Async @EventListener`.

**Note:** This area is lower priority because the existing coupling is manageable and the repair mechanism is already asynchronous.

---

### 4.4 Area 4 — Write Quorum Failure Notification (Deferred)

**Current Behavior:**  
When write quorum is not achieved in `LoadBalancerImpl.write()`, the failure is logged and an error response is returned. No event is emitted.

**Refactored Behavior:**  
A `WriteQuorumFailureEvent` is published on quorum failure, enabling future monitoring, alerting, or retry-queue components.

**Note:** This area is deferred until concrete consumers for write failure events are identified (YAGNI principle).

---

## 5. Feasibility Assessment

### 5.1 Feasibility Matrix

| Criteria | Evaluation |
|---|---|
| **Technical Feasibility** | High. Spring `ApplicationEventPublisher` / `@EventListener` is already available on the classpath via `spring-context`. No additional libraries or infrastructure required. |
| **Coupling Reduction** | Significant. `MqttSubscriberService` currently depends on both `ConsistentHashService` and `NodeStateSyncService`. Post-refactoring, it depends only on `ApplicationEventPublisher` (a Spring framework interface). |
| **Extensibility Gain** | High. New event listeners can be added as independent Spring beans without modifying any existing class. |
| **Complexity Overhead** | Low. Spring events are in-process, synchronous by default. The event dispatch mechanism is well-understood and widely adopted in Spring applications. |
| **Testing Impact** | Positive. Publishers can be tested by verifying events are published (using `ApplicationEvents` test utility or mocking). Listeners can be tested by directly invoking the handler method with a constructed event. |
| **Performance Impact** | Negligible. Spring `ApplicationEvent` dispatch involves no serialization, no network I/O, and no thread context switching (when synchronous). Measured overhead is sub-microsecond per event dispatch. |
| **Backward Compatibility** | Full. All REST API contracts, MQTT external communication, and consistent hashing behavior remain unchanged. The refactoring is purely internal. |

### 5.2 Assessment Result

The event-driven refactoring using the Observer Pattern (via Spring Application Events) is **feasible, low-risk, and recommended** for Areas 1 and 2.

---

## 6. Impact Analysis

### 6.1 Positive Impacts

| Impact Area | Description |
|---|---|
| **Decoupling** | `MqttSubscriberService` no longer requires a direct reference to `ConsistentHashService`. It publishes domain events; the hash service listens. This eliminates a compile-time dependency between the registry and service layers. |
| **Open/Closed Principle** | New features (metrics counters, alerting, connection pool warm-up, dashboard updates) can be implemented as new `@EventListener` beans without modifying any existing class. |
| **Testability** | Components become independently testable. Publishers are validated by asserting events are emitted. Listeners are validated by constructing events and invoking handler methods directly. |
| **Observability** | Events serve as natural instrumentation points for logging, Micrometer metrics (e.g., `node.added.count`, `node.removed.count`), and distributed tracing span annotations. |
| **Resilience** | MQTT connection state events enable reactive fallback behaviors, such as dynamically increasing REST polling frequency when the MQTT broker is unreachable. |
| **Domain Model Consistency** | The `NodeEvent` and `EventType` classes already exist in the codebase for MQTT message deserialization. Extending this event vocabulary for internal use creates a unified domain event model. |

### 6.2 Risk Assessment

| Risk | Severity | Likelihood | Mitigation |
|---|---|---|---|
| **Event Ordering** | Medium | Low | Node state events remain synchronous (default Spring behavior). Synchronous dispatch guarantees same-thread, in-order execution. The `@Order` annotation provides explicit ordering control if multiple listeners exist. |
| **Hidden Control Flow** | Low | Medium | Addressed through naming conventions (`*Event`, `*EventListener`), package organization (`event/`), Javadoc on all event classes, and IDE navigation support (IntelliJ "Find Usages" resolves `@EventListener` references). |
| **Error Propagation** | Medium | Low | Synchronous listeners propagate exceptions to the publisher. All `@EventListener` methods must implement try-catch blocks. Async listeners use a configured `AsyncUncaughtExceptionHandler`. |
| **Over-Engineering** | Low | Low | Scope limited to Areas 1 and 2 where clear multi-consumer potential exists. Areas 3 and 4 are deferred per the YAGNI principle. |

### 6.3 Components Not Affected

The following components remain unchanged by this refactoring:

- **`LoadBalancerController`** — REST API endpoints and request/response contracts.
- **`LoadBalancerImpl`** — Cache read/write operations and quorum logic (within Phase 1 scope).
- **`ReadRepairService`** — Async repair mechanism (within Phase 1 scope).
- **`MultipleNodeSelectionStrategy` / `NodeSelectionStrategy`** — Node selection logic.
- **`CacheNode`, `StoredValue`, `RegisteredCacheNodeResponse`** — Domain models and DTOs.
- **`application.properties`** — No new configuration properties required for Spring events.
- **`MqttConfig`, `SwaggerConfig`** — Infrastructure configuration.

---

## 7. Implementation Plan

### Phase 1 — Node State Event-Driven Updates (High Priority)

| Step | Description |
|---|---|
| 1 | Create `NodeStateChangedEvent` class extending `ApplicationEvent` with fields: `eventType` (NODE_ADDED/NODE_REMOVED), `nodeId`, `host`, `port`. |
| 2 | Inject `ApplicationEventPublisher` into `MqttSubscriberService`. Replace direct `hashingService.addNode()` / `removeNode()` calls in `handleMessage()` with `publishEvent(new NodeStateChangedEvent(...))`. |
| 3 | Inject `ApplicationEventPublisher` into `NodeStateSyncService`. Replace direct `hashingService.addNode()` / `removeNode()` calls in `syncNodes()` with event publishing. |
| 4 | Remove `ConsistentHashService` dependency from `MqttSubscriberService` and `NodeStateSyncService`. |
| 5 | Add `@EventListener` method in `ConsistentHashService` that handles `NodeStateChangedEvent` and performs the `addNode()` / `removeNode()` operations. |
| 6 | Update all affected unit tests to verify event publishing (publisher side) and event handling (listener side). |

### Phase 2 — MQTT Connection Lifecycle Events (Medium Priority)

| Step | Description |
|---|---|
| 1 | Create `MqttConnectionStateEvent` class with an enum status field: `CONNECTED`, `DISCONNECTED`, `RECONNECTING`. |
| 2 | Publish `MqttConnectionStateEvent` from `MqttSubscriberService` at each connection lifecycle transition: initial connect, connection lost, reconnection attempt, reconnection success. |
| 3 | Create `ConnectionHealthMonitor` bean with an `@EventListener` for `MqttConnectionStateEvent` to log and expose connection state via actuator or metrics. |
| 4 | Update unit tests for `MqttSubscriberService` to verify connection state events are published. |

### Phase 3 — Read Repair Decoupling (Low Priority)

| Step | Description |
|---|---|
| 1 | Create `CacheReadCompletedEvent` containing the cache key, selected nodes, per-node responses, and the resolved latest value. |
| 2 | Publish `CacheReadCompletedEvent` from `LoadBalancerImpl.read()` after quorum evaluation. |
| 3 | Add `@Async @EventListener` in `ReadRepairService` to handle `CacheReadCompletedEvent` and trigger repair logic. |
| 4 | Remove direct `ReadRepairService` dependency from `LoadBalancerImpl`. |
| 5 | Update unit tests. |

### Phase 4 — Write Failure Events (Deferred)

| Step | Description |
|---|---|
| 1 | Create `WriteQuorumFailureEvent` with cache key, attempted nodes, and success count. |
| 2 | Publish from `LoadBalancerImpl.write()` when quorum is not reached. |
| 3 | Implement consumer listeners when monitoring or retry features are developed. |

---

## 8. Affected Components

### 8.1 New Files

| File | Description |
|---|---|
| `event/NodeStateChangedEvent.java` | Spring Application Event for node topology changes |
| `event/MqttConnectionStateEvent.java` | Spring Application Event for MQTT connection lifecycle |

### 8.2 Modified Files

| File | Nature of Change |
|---|---|
| `registry/MqttSubscriberService.java` | Replace direct `ConsistentHashService` calls with `ApplicationEventPublisher.publishEvent()`. Remove `ConsistentHashService` dependency. |
| `registry/NodeStateSyncService.java` | Replace direct `ConsistentHashService` calls with `ApplicationEventPublisher.publishEvent()`. Remove `ConsistentHashService` dependency. |
| `service/consistent_hash/ConsistentHashService.java` | Add `@EventListener` method for `NodeStateChangedEvent`. |
| `config/AsyncConfig.java` | Add async event executor bean (required only if Phase 3 is implemented). |

### 8.3 Modified Test Files

| File | Nature of Change |
|---|---|
| `registry/MqttSubscriberServiceTest.java` | Verify event publication; mock `ApplicationEventPublisher`. |
| `registry/NodeStateSyncServiceTest.java` | Verify event publication; mock `ApplicationEventPublisher`. |
| `service/consistent_hash/ConsistentHashServiceTest.java` | Test `@EventListener` handler with constructed events. |

---

## 9. Conclusion

| Question | Finding |
|---|---|
| **Recommended Design Pattern** | **Observer Pattern**, implemented via Spring `ApplicationEventPublisher` / `@EventListener` (which also serves as a Mediator, decoupling publishers from subscribers). |
| **Is event-driven refactoring appropriate?** | **Yes** — for node state management (Area 1) and MQTT connection lifecycle (Area 2). The existing tight coupling between the registry layer and the consistent hashing service limits extensibility and violates the Open/Closed Principle. |
| **Does it introduce breaking changes?** | **No**. The refactoring is entirely internal. REST API contracts, MQTT external communication, consistent hashing logic, and quorum behavior are unaffected. |
| **Estimated effort** | **Low to Medium**. Spring's event infrastructure is already available on the classpath. No additional libraries, message brokers, or infrastructure changes are required. |
| **Risk level** | **Low**. The primary risk (hidden control flow) is mitigated through naming conventions, documentation, and IDE support. |
| **Recommended approach** | Begin with **Phase 1** (Node State Events). Proceed to Phase 2 (MQTT Connection Events) upon completion. Defer Phases 3 and 4 until concrete consumers are identified. |
