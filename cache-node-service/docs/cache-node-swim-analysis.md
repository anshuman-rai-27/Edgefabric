# Cache Node SWIM: Exact File-by-File and Field-by-Field Analysis

This document focuses on the SWIM subsystem in `cache-node-service` and explains:
- how each SWIM file is used,
- how protocol flows run at runtime,
- and how each important property/variable is set, read, and impacts behavior.

---

## 1) SWIM subsystem map

SWIM code root:
`cache-node-service/src/main/java/com/epam/edgefabric/cache_node_service/swim`

Core responsibility split:
- Config: `config/SwimConfig.java`
- Data model: `model/*`
- Membership state machine: `membership/MembershipList.java`
- Gossip retransmit queue: `gossip/PiggybackQueue.java`
- Failure detection loop: `detection/FailureDetector.java`
- Suspicion timers: `detection/SuspicionTimer.java`
- Message router: `handler/MessageHandler.java`
- UDP transport and codec: `transport/UdpTransport.java`, `transport/MessageCodec.java`
- HTTP join/inspect endpoints: `controller/SwimController.java`
- Membership events: `event/MembershipEvent.java`

---

## 2) End-to-end runtime flows (with diagrams)

### 2.1 Startup and join flow

```mermaid
sequenceDiagram
    participant App as Spring App
    participant FD as FailureDetector
    participant UDP as UdpTransport
    participant MH as MessageHandler
    participant Seed as Seed /swim/join
    participant ML as MembershipList
    participant PQ as PiggybackQueue

    App->>FD: start() on ApplicationReadyEvent
    FD->>MH: setUdpTransport(udpTransport)
    FD->>UDP: setMessageListener(messageHandler::handleMessage)
    FD->>UDP: start()
    FD->>Seed: POST /swim/join (JoinRequest)
    Seed-->>FD: JoinResponse(active members)
    FD->>ML: addMemberFromJoin(member)
    FD->>PQ: enqueue(member update)
    FD->>FD: schedule probeCycle every probeInterval
```

What happens:
- `FailureDetector.start()` wires components and starts UDP receive loop.
- Node tries seeds in `swim.seed-nodes` via HTTP `POST /swim/join`.
- On success, received member updates are inserted into local membership and queued for piggyback spread.
- Probe scheduler starts and continuously runs direct/indirect probing.

### 2.2 Direct probe flow (`PING -> ACK`)

```mermaid
sequenceDiagram
    participant A as Prober node
    participant B as Target node

    A->>A: seq = nextSequenceNumber()
    A->>A: future = expectAck(seq)
    A->>B: UDP PING(seq, piggyback)
    B->>B: processIncomingPiggyback()
    B->>A: UDP ACK(seq, piggyback)
    A->>A: handleAck() completes future
    A->>A: directProbe success
```

If ACK is not received by `swim.probe-timeout`, direct probe fails.

### 2.3 Indirect probe flow (`PING_REQ`)

```mermaid
sequenceDiagram
    participant A as Requester
    participant I as Intermediary
    participant T as Target

    A->>A: seq = nextSequenceNumber(); expectAck(seq)
    A->>I: UDP PING_REQ(seq, target info)
    I->>T: UDP proxy PING(proxySeq)
    T->>I: UDP ACK(proxySeq)
    I->>A: UDP ACK(original seq)
    A->>A: handleAck() completes future
```

If no intermediary returns ACK before `swim.indirect-probe-timeout`, indirect probe fails.

### 2.4 Suspicion to dead flow

```mermaid
stateDiagram-v2
    [*] --> ALIVE
    ALIVE --> SUSPECT: direct+indirect probes fail
    SUSPECT --> ALIVE: refutation gossip with higher incarnation
    SUSPECT --> DEAD: suspicion timer expires
    ALIVE --> LEFT: graceful shutdown
    DEAD --> [*]: reclaimed after deadNodeReclaimTime
    LEFT --> [*]: reclaimed after deadNodeReclaimTime
```

Implementation path:
- mark suspect: `MembershipList.markSuspect()`
- start timer: `SuspicionTimer.startTimer()`
- expire timer: `SuspicionTimer.checkExpiredTimers()`
- declare dead: `MembershipList.markDead()`
- gossip transition: `PiggybackQueue.enqueue(update)`

### 2.5 Piggyback dissemination flow

```mermaid
flowchart LR
    A[State change in membership] --> B[enqueue MemberUpdate]
    B --> C[getUpdatesForMessage() on every outgoing message]
    C --> D[Attach updates to PING/ACK/PING_REQ]
    D --> E[Remote node processIncomingPiggyback()]
    E --> F[applyUpdate() + maybe enqueue again]
    F --> C
```

Key point: dissemination is epidemic. Updates are retried a bounded number of times based on cluster size.

---

## 3) File-by-file exact explanation

### 3.1 `config/SwimConfig.java`

Purpose:
- Binds `swim.*` properties and provides protocol tuning knobs.
- Exposes `ObjectMapper` bean used by message codec.

Key fields and exact use:
- `nodeId`: local identity; written from config; read by nearly all components for self checks and sender identity.
- `bindAddress`: UDP bind address and advertised sender address in SWIM packets.
- `swimPort`: UDP listening/sending port.
- `httpPort`: advertised HTTP port in join/member records.
- `seedNodes`: list of HTTP seed URLs used by `FailureDetector.joinCluster()`.
- `probeInterval`: scheduler period for `probeCycle`.
- `probeTimeout`: timeout for direct probe ACK and intermediary proxy ping timeout.
- `indirectProbeTimeout`: timeout while waiting for any forwarded ACK from intermediaries.
- `indirectProbes`: number of intermediaries selected in indirect probe.
- `suspicionMultiplier`: factor in suspicion timeout formula.
- `deadNodeReclaimTime`: retention/cooldown for dead/left entries before cleanup and join acceptance.

Helper method:
- `calculateSuspicionTimeout(clusterSize)`:
  - if cluster size <= 1: `suspicionMultiplier * probeInterval`
  - else: `suspicionMultiplier * log2(clusterSize) * probeInterval`

### 3.2 `model/*`

`Member.java`
- Represents a membership table row.
- `lastStateChange` updates when `setState` is called; used for reclaim cleanup and join rejection windows.

`MemberState.java`
- State enum and helpers:
  - `isActive()`: `ALIVE` or `SUSPECT`
  - `isRemoved()`: `DEAD` or `LEFT`

`MemberUpdate.java`
- Transfer form of membership info attached in piggyback and join responses.

`SwimMessage.java`
- UDP payload for all SWIM packet types.
- Common fields used by all messages: `type`, `sequenceNumber`, sender fields, `piggyback`.
- `PING_REQ` adds target + requester fields for proxy route.

`JoinRequest.java` and `JoinResponse.java`
- HTTP control-plane payloads for bootstrap join.

### 3.3 `membership/MembershipList.java`

Purpose:
- Canonical, thread-safe membership table and update conflict resolver.

Important internal variables:
- `members`: `ConcurrentHashMap<String, Member>` state source of truth.
- `probeOrder`, `probeIndex`, `probeLock`: randomized fair probing rotation.

Critical methods:
- `init()`: inserts self as `ALIVE` incarnation 0.
- `applyUpdate(update)`: main state machine entry for incoming gossip.
- `handleSelfUpdate(update)`:
  - on `SUSPECT` about self: bump incarnation and refute (`ALIVE`), returns `SELF_REFUTED` with broadcast update.
  - on `DEAD` about self: returns `SELF_DECLARED_DEAD`.
- `handleRemoteUpdate(update)`:
  - inserts new remote member unless update is removed state.
  - applies incoming state/address/ports/incarnation based on implemented rules.
- `markSuspect(nodeId)`: local failure detector transition to `SUSPECT` if currently `ALIVE`.
- `markDead(nodeId)`: `SUSPECT/ALIVE -> DEAD` when suspicion expires.
- `removeExpiredDeadNodes(reclaimMs)`: physically remove `DEAD/LEFT` rows older than reclaim window.
- `addMemberFromJoin(update)`: trusted bootstrap insert/update from seed response.

Result wrapper:
- `ApplyResult` communicates actions to `MessageHandler`:
  - `NO_CHANGE`, `STATE_CHANGED`, `SELF_REFUTED`, `SELF_DECLARED_DEAD`.

### 3.4 `gossip/PiggybackQueue.java`

Purpose:
- Retransmit membership updates on normal protocol traffic.

Internal variables:
- `entries`: one queue entry per node ID.
- `PiggybackEntry.update`: latest member update for node.
- `PiggybackEntry.transmitCount`: increases each time selected for a message.
- `PiggybackEntry.addedAt`: enqueue timestamp.

Core behavior:
- `enqueue(update)`: replace existing node entry with newest state and reset transmission count.
- `getUpdatesForMessage(maxItems, clusterSize)`:
  - picks lowest transmit-count entries first,
  - increments their counts,
  - removes entries reaching `calculateMaxTransmits(clusterSize)`.
- `maxEntriesPerMessage(clusterSize)`: bounded per-message piggyback size to limit UDP payload growth.

### 3.5 `detection/SuspicionTimer.java`

Purpose:
- Tracks active suspicion deadlines per node.

Internal variables:
- `timers`: map node ID -> `SuspicionEntry`.
- `SuspicionEntry.startedAt`, `expiresAt`, `timeoutMs`: timer bookkeeping.

Methods:
- `startTimer(nodeId, clusterSize)`: creates timer only if absent.
- `cancelTimer(nodeId)`: called when node recovers or final state reached.
- `checkExpiredTimers()`: returns nodes whose timer crossed deadline and removes their timers.

### 3.6 `detection/FailureDetector.java`

Purpose:
- Main lifecycle and probe orchestrator.

Important variables:
- `probeScheduler`: single-thread scheduled executor for periodic probe loop.
- `started`: idempotency guard for start.
- references to all collaborators (`membershipList`, `piggybackQueue`, `suspicionTimer`, `messageHandler`, `udpTransport`, `eventPublisher`).

Main flow methods:
- `start()`: initialize wiring, UDP start, join seeds, schedule probes.
- `joinCluster()`: tries each seed URL; on accepted join imports member snapshot.
- `probeCycle()`:
  1. process expired suspicion timers -> mark dead + gossip + event,
  2. reclaim stale removed rows,
  3. pick next target,
  4. direct probe,
  5. indirect probe if needed,
  6. mark suspect + start timer on complete probe failure.
- `directProbe(target)`: sends one `PING`, waits `probeTimeout` for matching ACK.
- `indirectProbe(target)`: sends `PING_REQ` to random peers and waits `indirectProbeTimeout` for any forwarded ACK.
- `shutdown()`: mark self `LEFT`, best-effort broadcast, stop scheduler/UDP, cancel timers.

### 3.7 `handler/MessageHandler.java`

Purpose:
- UDP packet router and gossip state transition executor.

Important variables:
- `sequenceCounter`: generates monotonic local sequence numbers.
- `pendingAcks`: map of expected ACK futures keyed by sequence number.
- `udpTransport`: injected post-construction to break circular dependency.

Exact method behavior:
- `handleMessage(msg, senderAddr)`: route by `msg.type` to `handlePing`, `handleAck`, `handlePingReq`.
- `handlePing(...)`:
  - process incoming piggyback,
  - add unknown sender as `ALIVE` if absent,
  - reply ACK echoing same `sequenceNumber`.
- `handleAck(...)`:
  - process piggyback,
  - complete and remove matching pending future.
- `handlePingReq(...)`:
  - process piggyback,
  - send proxy ping to target,
  - on proxy ACK forward ACK to requester with requester's original sequence number.
- `processIncomingPiggyback(updates)`:
  - applies each update via `MembershipList.applyUpdate()` and handles resulting action.
- `handleStateChanged(...)`:
  - re-enqueue update for spread,
  - manage suspicion timers,
  - publish `MembershipEvent` by transition.

### 3.8 `transport/MessageCodec.java` and `transport/UdpTransport.java`

`MessageCodec.java`
- Serializes/deserializes `SwimMessage` as JSON bytes.
- `MAX_PACKET_SIZE=1400` warns when payload is too large.

`UdpTransport.java`
- Owns datagram socket, send operation, receive loop thread.
- `messageListener` callback delivers decoded messages to `MessageHandler`.
- `SOCKET_TIMEOUT_MS` allows receive loop to periodically check shutdown flag.

### 3.9 `controller/SwimController.java`

Endpoints and usage:
- `POST /swim/join`
  - validates request,
  - rejects recent dead node rejoin inside reclaim window,
  - adds joining member as `ALIVE`, enqueues gossip,
  - returns active members snapshot.
- `GET /swim/members`: all known members.
- `GET /swim/members/active`: active members only.
- `GET /swim/health`: diagnostic view of counts, timers, queue, and computed suspicion timeout.

### 3.10 `event/MembershipEvent.java`

Purpose:
- Standardized event payload for membership transitions.
- Used by listeners (for example `service/ServiceRegistryNotifier.java` listens for `MEMBER_DEAD` and notifies registry).

---

## 4) SWIM property usage table (where set/read/impact)

| Property | Set from | Primary reads | Runtime impact |
|---|---|---|---|
| `swim.node-id` | `application.properties` / env | `MembershipList`, `FailureDetector`, `MessageHandler`, `SwimController` | identity, self-filtering, sender metadata |
| `swim.bind-address` | config | `UdpTransport.start`, `SwimMessage.create*`, `FailureDetector.joinCluster` self URL checks | bind interface + advertised sender address |
| `swim.swim-port` | config | `UdpTransport.start`, outgoing SWIM message sender port | UDP listen/send endpoint |
| `swim.http-port` | config binding (not present in current `application.properties`) | join payloads, member metadata, `/swim/health` | advertised HTTP endpoint in membership |
| `swim.seed-nodes[]` | config | `FailureDetector.joinCluster` | bootstrap join path |
| `swim.probe-interval` | config | scheduler period, suspicion timeout formula | detection cadence |
| `swim.probe-timeout` | config | direct probe wait; proxy ping wait in `MessageHandler` | false-positive vs detection-speed tradeoff |
| `swim.indirect-probe-timeout` | config | `FailureDetector.indirectProbe` wait | indirect confirmation window |
| `swim.indirect-probes` | config | intermediary fanout count | reliability of indirect probing |
| `swim.suspicion-multiplier` | config | `calculateSuspicionTimeout` | suspicion grace period scaling |
| `swim.dead-node-reclaim-time` | config | join rejection and removed-row cleanup | ID reuse cooldown and table retention |

---

## 5) Variable-level reference by class (exact usage)

### `FailureDetector` variable usage
- `config`: read in startup logs, join request creation, timing values, probe fanout/timeouts.
- `membershipList`: read/write for target selection, transitions, cleanup.
- `piggybackQueue`: read when building outgoing messages; write when transitions happen.
- `suspicionTimer`: timer lifecycle management in probe cycle.
- `messageHandler`: sequence allocation + ACK future lifecycle.
- `udpTransport`: send and receive loop lifecycle.
- `eventPublisher`: emits `MembershipEvent` after significant transitions.
- `probeScheduler`: periodic execution of `probeCycleSafe`.
- `started`: prevents duplicate startup initialization.

### `MessageHandler` variable usage
- `sequenceCounter`: incremented in `nextSequenceNumber()`.
- `pendingAcks`: `expectAck` inserts; `handleAck` removes/completes; timeout paths cancel/remove.
- `udpTransport`: used to send ACK, proxy PING, forwarded ACK.
- `membershipList`: applies incoming updates and discovers unknown senders.
- `piggybackQueue`: re-broadcast on changes; build piggyback for outgoing responses.
- `suspicionTimer`: start/cancel based on state transitions.

### `MembershipList` variable usage
- `members`: authoritative membership map, mutated via `compute` APIs.
- `probeOrder`/`probeIndex`: randomized probe scheduling over active non-self nodes.
- `probeLock`: synchronization around probe order iteration/rebuild.

### `PiggybackQueue` variable usage
- `entries`: queue map storing latest update per node.
- `transmitCount`: controls send priority and expiration of gossip entry.
- `addedAt`: available for diagnostics and potential aging logic.

### `SuspicionTimer` variable usage
- `timers`: active suspicion map.
- `SuspicionEntry.expiresAt`: checked on each probe cycle for escalation.
- `SuspicionEntry.timeoutMs`: log diagnostics and observability.

### `UdpTransport` variable usage
- `socket`: active UDP transport endpoint.
- `receiveThread`: background loop for packet receive/decode.
- `running`: controls lifecycle and shutdown.
- `messageListener`: callback into protocol logic.

---

## 6) Current config values observed in repository

From `cache-node-service/src/main/resources/application.properties`:
- `swim.node-id=${SWIM_NODE_ID:node-1}`
- `swim.bind-address=127.0.0.1`
- `swim.swim-port=9081`
- `swim.seed-nodes[0]=http://localhost:8081`
- `swim.seed-nodes[1]=http://localhost:8082`
- `swim.probe-interval=1000`
- `swim.probe-timeout=500`
- `swim.indirect-probe-timeout=1000`
- `swim.indirect-probes=3`
- `swim.suspicion-multiplier=4`
- `swim.dead-node-reclaim-time=30000`

Important note:
- `swim.http-port` is not set in this file, but `SwimConfig` requires `httpPort` for join/member metadata. In practice this should be provided through env/profile/compose overrides.

---

## 7) Known behavior notes and edge cases

- Equal-incarnation update handling in `MembershipList.handleRemoteUpdate()` currently applies state in a broad condition (`incarnation equal OR state equal`), which is more permissive than strict SWIM tie-break rules.
- Unknown sender handling in `MessageHandler.addUnknownSender()` inserts member with `httpPort=0` until corrected by later gossip/join updates.
- `JOIN` endpoint rejects recently dead nodes until reclaim window passes.
- Self-dead detection (`SELF_DECLARED_DEAD`) currently logs hard error; automatic rejoin is TODO.

---

## 8) Quick verification checklist for operators

- Ensure each node has unique `swim.node-id`.
- Ensure `swim.http-port` is bound per instance.
- Ensure all nodes can reach each other on UDP `swim.swim-port`.
- Seed list should include at least one reachable existing node.
- Tune probe/suspicion values for your network latency profile.
