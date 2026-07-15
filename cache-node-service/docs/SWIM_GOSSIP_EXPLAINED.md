# SWIM Gossip Protocol — Approach, Flow & Code Walkthrough

---

## Part 1: The Approach (What & Why)

### What is SWIM?

**SWIM** (Scalable Weakly-consistent Infection-style process group Membership) is a **peer-to-peer failure detection and membership protocol**. Instead of every node heartbeating every other node (O(N²) bandwidth), SWIM uses **random probing** — each node pings one random peer per cycle — giving **O(N) bandwidth**.

### Why SWIM in this project?

In EdgeFabric Atlas, 3 cache nodes need to **know which peers are alive** so that:
- Dead nodes get deregistered from the Service Registry.
- The Load Balancer (via MQTT events) can update its consistent hash ring.
- The cluster self-heals without a centralized heartbeat coordinator.

---

## Part 2: The Flow (How It Works End-to-End)

### 2.1 — Cluster Join (HTTP)

```
New Node                    Seed Node (existing)
   │                              │
   │── POST /swim/join ──────────>│  (JoinRequest: nodeId, address, swimPort, httpPort)
   │                              │── adds new node to MembershipList
   │                              │── enqueues NODE_ADDED in PiggybackQueue
   │<──── JoinResponse ──────────│  (accepted=true, members=[all active members])
   │                              │
   │── adds all received members  │
   │   to own MembershipList      │
```

- The **first node** finds no reachable seeds → starts alone.
- **Subsequent nodes** POST to a seed, get back the full active member list, and bootstrap their local membership table.

### 2.2 — Periodic Probe Cycle (UDP, every 1 second)

This is the **heart of SWIM**, running on a `ScheduledExecutorService`:

```
Every probeInterval (1s):

   ┌──────────────────────────────────────────────────────────┐
   │ 1. Check suspicion timers — any expired? → mark DEAD     │
   │ 2. Clean up old DEAD/LEFT entries (reclaim after 30s)     │
   │ 3. Pick next probe target (round-robin, shuffled)         │
   │ 4. DIRECT PROBE → send PING via UDP                      │
   │    ├─ ACK received within 500ms? → target is ALIVE ✓     │
   │    └─ Timeout?                                            │
   │       5. INDIRECT PROBE → send PING_REQ to K=3 peers     │
   │          ├─ Any ACK forwarded back within 1s? → ALIVE ✓  │
   │          └─ All timeout? → mark SUSPECT, start timer      │
   └──────────────────────────────────────────────────────────┘
```

### 2.3 — Direct Probe (PING → ACK)

```
  Node A                    Node B (target)
    │                           │
    │── PING (seq=42) ────────>│  (+ piggybacked gossip updates)
    │                           │── processes piggyback gossip
    │                           │── creates ACK (seq=42)
    │<── ACK (seq=42) ────────│  (+ piggybacked gossip updates)
    │                           │
    │── processes piggyback     │
    │── "B is ALIVE" ✓         │
```

### 2.4 — Indirect Probe (PING_REQ → proxy PING → ACK forwarded)

When direct PING fails (network partition, temporary packet loss):

```
  Node A              Node C (intermediary)        Node B (target)
    │                        │                          │
    │── PING_REQ(B) ───────>│                          │
    │   (seq=42)             │── PING (seq=99) ──────>│
    │                        │                          │── ACK (seq=99)
    │                        │<── ACK (seq=99) ───────│
    │                        │                          │
    │<── ACK (seq=42) ──────│  (forwarded back)        │
    │                        │                          │
    │── "B is ALIVE" ✓      │                          │
```

This gives B a **second chance** through a different network path. If all K intermediaries also can't reach B → B is truly unreachable.

### 2.5 — Suspicion & Declaration of Death

```
  ALIVE ──(probe fails)──> SUSPECT ──(timer expires)──> DEAD
                               │                          │
                               │<──(probe succeeds)───── ALIVE (recovered)
                               │
                               │<──(self refutes)─────── ALIVE (incarnation++)
```

- **SUSPECT**: "This node might be dead." A timer starts: `4 × log₂(N) × probeInterval`.
- If the timer expires without recovery → **DEAD**.
- If the suspected node hears about its own suspicion (via gossip), it **refutes** by bumping its incarnation number.

### 2.6 — Gossip Dissemination (Piggybacking)

Instead of separate gossip messages, membership updates are **piggybacked onto PING/ACK/PING_REQ** messages. This is the "infection-style" part:

```
PiggybackQueue holds: [  {B: SUSPECT, inc:3},  {D: ALIVE, inc:5}  ]

When Node A sends PING to Node C:
  PING payload = { type:PING, seq:42, sender:A, piggyback: [{B:SUSPECT,3}, {D:ALIVE,5}] }

Node C receives → applies updates to its own MembershipList → re-enqueues for further spread.
```

Each update has a **transmit counter**. After being sent `3 × log₂(N)` times, it's evicted from the queue (everyone has heard it by then).

### 2.7 — Incarnation Numbers (Anti-Entropy)

Prevents stale gossip from overriding fresh state:
- Higher incarnation always wins.
- Same incarnation → higher-priority state wins: `ALIVE(1) < SUSPECT(2) < DEAD(3) < LEFT(4)`.
- If I hear "you are SUSPECT at incarnation 5", I refute by setting my incarnation to 6 and broadcasting ALIVE.

### 2.8 — Graceful Shutdown

```
  Node A (shutting down)           Peers
    │                                │
    │── marks self as LEFT           │
    │── enqueues LEFT in piggyback   │
    │── sends 3 PINGs to random peers│
    │   (carrying LEFT piggyback)    │
    │── waits 100ms                  │
    │── stops scheduler, UDP, timers │
```

### 2.9 — Singleton Rejoin (Isolation Recovery)

If a node finds itself alone (no probe targets) for `3` consecutive cycles, it attempts to re-join via seed nodes asynchronously. This handles network partition recovery.

---

## Part 3: Code & Implementation Walkthrough

### Package Structure

```
swim/
├── config/        SwimConfig          – all tuning knobs (ports, timeouts, multipliers)
├── model/         Member              – a cluster member (nodeId, address, state, incarnation)
│                  MemberState         – enum: ALIVE, SUSPECT, DEAD, LEFT
│                  MemberUpdate        – lightweight DTO for gossip transmission
│                  SwimMessage         – UDP message: PING / ACK / PING_REQ + piggyback
│                  JoinRequest/Response – HTTP join handshake DTOs
├── transport/     UdpTransport        – UDP socket: send/receive, address resolution
│                  MessageCodec        – Jackson JSON ↔ byte[] serialization
├── membership/    MembershipList      – thread-safe ConcurrentHashMap membership table
├── gossip/        PiggybackQueue      – bounded queue of updates to piggyback on messages
├── detection/     FailureDetector     – orchestrator: probe cycle, join, shutdown
│                  SuspicionTimer      – per-node countdown timers for SUSPECT → DEAD
├── handler/       MessageHandler      – processes incoming PING/ACK/PING_REQ + gossip
├── event/         MembershipEvent     – Spring ApplicationEvent for membership changes
└── controller/    SwimController      – HTTP endpoints: /swim/join, /swim/members, /swim/health
```

---

### 3.1 — `SwimConfig` (Configuration)

```
@ConfigurationProperties(prefix = "swim")
```

| Property | Default | Purpose |
|---|---|---|
| `nodeId` | — | Unique node identity (e.g. `cache-node-1`) |
| `bindAddress` | `127.0.0.1` | UDP socket bind interface |
| `advertiseAddress` | auto-resolved | IP shared with peers in gossip |
| `swimPort` | — | UDP port (9081-9083) |
| `httpPort` | — | HTTP port (8081-8083) |
| `seedNodes` | `[]` | List of `http://host:port` for initial join |
| `probeInterval` | `1000ms` | How often to probe |
| `probeTimeout` | `500ms` | Direct ping timeout |
| `indirectProbeTimeout` | `1000ms` | Indirect ping timeout |
| `indirectProbes` | `3` | Number of intermediaries (K) |
| `suspicionMultiplier` | `4` | Suspicion timeout = `4 × log₂(N) × probeInterval` |
| `deadNodeReclaimTime` | `30000ms` | How long to keep DEAD entries before removal |
| `singletonRejoinTriggerCycles` | `3` | Isolation cycles before rejoin attempt |

Key method: `calculateSuspicionTimeout(clusterSize)` → scales logarithmically with cluster size.

---

### 3.2 — `Member` & `MemberState` (Data Model)

**`MemberState`** enum with priority-based override semantics:
```java
ALIVE(1) → SUSPECT(2) → DEAD(3) → LEFT(4)
```
- `overrides(other)` — higher priority state wins at same incarnation.
- `isActive()` — ALIVE or SUSPECT (still participates in probing).
- `isRemoved()` — DEAD or LEFT (scheduled for cleanup).

**`Member`** — full member record (nodeId, address, swimPort, httpPort, state, incarnation, lastStateChange). Equality is by `nodeId` only.

**`MemberUpdate`** — lightweight DTO (same fields, no helper methods). Used in gossip piggyback and join responses.

---

### 3.3 — `UdpTransport` (Network Layer)

The raw UDP I/O layer:

- **`start()`**: Binds a `DatagramSocket`, resolves the advertise address (explicit → from bind → auto-detect via OS routing trick), starts a daemon `receiveLoop` thread.
- **`send(address, port, message)`**: Encodes via `MessageCodec` → sends `DatagramPacket`.
- **`receiveLoop()`**: Blocking loop with 1s socket timeout. Decodes incoming packets → dispatches to `messageListener` (which is `MessageHandler::handleMessage`).
- **`stop()`**: Closes socket, joins receive thread.

**`MessageCodec`**: Jackson ObjectMapper JSON serialization. Warns if packet > 1200 bytes (UDP MTU safety).

---

### 3.4 — `MembershipList` (Membership Table)

Thread-safe via `ConcurrentHashMap<String, Member>` + `compute()`/`computeIfPresent()` for atomic updates.

**Key methods:**

- **`applyUpdate(MemberUpdate)`** — The SWIM state-machine. Returns an `ApplyResult`:
  - **New member**: Add if not DEAD/LEFT.
  - **Higher incarnation**: Unconditionally accept new state.
  - **Same incarnation**: Accept if new state has higher priority (e.g., SUSPECT overrides ALIVE).
  - **Self-SUSPECT**: Refute by incrementing incarnation → broadcast ALIVE.
  - **Self-DEAD**: Log critical error, signal rejoin needed.

- **`getNextProbeTarget()`** — Round-robin through a shuffled list of active non-self members. Reshuffles when exhausted. This ensures **fair probing** — every node gets probed before any node is probed twice.

- **`getRandomMembers(count, excludeId)`** — Random selection for indirect probe intermediaries and shutdown broadcasts.

- **`removeExpiredDeadNodes(reclaimTimeMs)`** — Garbage-collects DEAD/LEFT entries older than 30s to prevent unbounded memory growth.

---

### 3.5 — `PiggybackQueue` (Gossip Dissemination)

The core gossip mechanism — a bounded priority queue:

```java
ConcurrentHashMap<String, PiggybackEntry>  // keyed by nodeId (latest update per node)
```

- **`enqueue(update)`**: Inserts/replaces. If node B goes ALIVE→SUSPECT→DEAD rapidly, only the latest (DEAD) is kept.
- **`getUpdatesForMessage(maxItems, clusterSize)`**: Sorts by `transmitCount` (least-transmitted first), picks up to `maxItems`, increments their counters. Removes entries that hit `maxTransmits = 3 × ⌈log₂(N+1)⌉`.
- **`maxEntriesPerMessage(clusterSize)`**: Limits piggyback size to `clamp(2 × log₂(N), 4, 10)` to stay within UDP packet limits.

This guarantees **epidemic-style convergence**: every update spreads to all nodes in O(log N) rounds.

---

### 3.6 — `MessageHandler` (Message Processing)

Processes all 3 message types received via UDP:

**`handlePing(ping)`**:
1. Process incoming piggyback gossip → `processIncomingPiggyback()`.
2. If sender is unknown → add to membership list (discovery via ping).
3. Build ACK with fresh piggyback from queue.
4. Send ACK back to sender via UDP.

**`handleAck(ack)`**:
1. Process incoming piggyback gossip.
2. Look up `pendingAcks` map by sequence number → complete the `CompletableFuture` (unblocks the waiting direct/indirect probe in `FailureDetector`).

**`handlePingReq(pingReq)`** — The proxy flow:
1. Process incoming piggyback.
2. Send a new PING (with new seqNo) to the **target** node.
3. Async: if target ACKs → forward an ACK (with **original seqNo**) back to the **requester**.

**`processIncomingPiggyback(updates)`** — For each gossip update:
- `STATE_CHANGED` → re-enqueue for further spread + start/cancel suspicion timers + publish Spring events.
- `SELF_REFUTED` → enqueue refutation (ALIVE with bumped incarnation).
- `SELF_DECLARED_DEAD` → log critical alert.

---

### 3.7 — `SuspicionTimer` (Countdown to Death)

```java
ConcurrentHashMap<String, SuspicionEntry>  // nodeId → {startedAt, expiresAt}
```

- **`startTimer(nodeId, clusterSize)`**: Creates entry with timeout = `4 × log₂(N) × probeInterval`. `computeIfAbsent` ensures only one timer per node.
- **`checkExpiredTimers()`**: Called every probe cycle. Returns list of nodeIds whose timers have expired → `FailureDetector` marks them DEAD.
- **`cancelTimer(nodeId)`**: Called when node recovers (gossip says ALIVE) or leaves.

The log-scaled timeout adapts: 3-node cluster ≈ 6.3s, 100-node cluster ≈ 26.6s — larger clusters get more grace time since probes take longer to reach everyone.

---

### 3.8 — `FailureDetector` (Orchestrator)

The **brain** that ties everything together. Triggered by `@EventListener(ApplicationReadyEvent.class)`:

**Startup** (`start()`):
1. Start UDP transport.
2. Update self address to resolved advertise IP.
3. Attempt cluster join via seeds (HTTP).
4. Start `probeScheduler` — fires `probeCycle()` every `probeInterval` ms.

**Probe Cycle** (`probeCycle()`):
1. `suspicionTimer.checkExpiredTimers()` → mark expired suspects as DEAD.
2. `membershipList.removeExpiredDeadNodes()` → garbage-collect old entries.
3. `membershipList.getNextProbeTarget()` → get next target (round-robin, shuffled).
4. `directProbe(target)` → PING + wait for ACK (500ms timeout).
5. If fails → `indirectProbe(target)` → PING_REQ to K=3 intermediaries (1s timeout).
6. If still fails → `markSuspect()` + enqueue gossip + start suspicion timer.

**Direct Probe** (`directProbe(target)`):
1. Get new sequence number.
2. Grab piggyback updates from queue.
3. Create PING message → send via UDP.
4. `expectAck(seqNo)` → wait on `CompletableFuture.get(500ms)`.
5. Return true/false.

**Indirect Probe** (`indirectProbe(target)`):
1. Get random intermediaries (excluding target).
2. Single sequence number for all PING_REQs.
3. Send PING_REQ to each intermediary.
4. Wait on single CompletableFuture (1s) — any intermediary's forwarded ACK completes it.

**Singleton Rejoin** (`maybeRejoinWhenIsolated()`):
- If alone for 3 cycles + cooldown passed → submit async rejoin via `rejoinExecutor` (never blocks probe thread).
- `AtomicBoolean rejoinInProgress` prevents multiple concurrent rejoin storms.

**Shutdown** (`@PreDestroy shutdown()`):
1. Mark self as LEFT.
2. Broadcast LEFT to 3 random peers via PING with piggyback.
3. Wait 100ms for messages to fly.
4. Stop scheduler, rejoin executor, UDP transport, cancel all timers.

---

### 3.9 — `SwimController` (HTTP Endpoints)

| Endpoint | Method | Purpose |
|---|---|---|
| `POST /swim/join` | Join | Validates request → adds member → returns active member list |
| `GET /swim/members` | Read | All members (including DEAD/LEFT) |
| `GET /swim/members/active` | Read | Only ALIVE + SUSPECT members |
| `GET /swim/health` | Read | Diagnostics: timers, queue size, config |

Notable logic in `/swim/join`: Rejects nodes declared DEAD within the last `deadNodeReclaimTime` (30s) to prevent flapping.

---

### 3.10 — `MembershipEvent` (Spring Integration)

Spring `ApplicationEvent` subclass. Published for every state transition:

| Event | Trigger |
|---|---|
| `MEMBER_JOINED` | New node discovered (gossip or join) |
| `MEMBER_SUSPECTED` | Node marked SUSPECT |
| `MEMBER_RECOVERED` | SUSPECT → ALIVE |
| `MEMBER_DEAD` | Suspicion timer expired |
| `MEMBER_LEFT` | Graceful shutdown |
| `SELF_REFUTED` | This node refuted false suspicion |

These events are consumed by listeners outside SWIM (e.g., to notify the Service Registry that a peer died).

---

## Summary: Data Flow Diagram

```
                    ┌─────────────────────────────────┐
                    │         FailureDetector          │
                    │  (probe scheduler, join, shutdown)│
                    └──────┬──────────┬───────────────┘
                           │          │
              ┌────────────▼──┐   ┌───▼────────────┐
              │  UdpTransport  │   │ MembershipList  │
              │  (send/recv)   │   │ (state machine) │
              └──────┬─────┬──┘   └───┬──────┬─────┘
                     │     │          │      │
              ┌──────▼─────▼──────────▼──┐   │
              │     MessageHandler        │   │
              │ (PING/ACK/PING_REQ logic) │   │
              └──────┬────────────────┬──┘   │
                     │                │      │
              ┌──────▼──────┐  ┌──────▼──────▼──────┐
              │ PiggybackQ   │  │  SuspicionTimer    │
              │ (gossip buf) │  │  (SUSPECT→DEAD)    │
              └─────────────┘  └────────────────────┘
                                        │
                                ┌───────▼────────┐
                                │ MembershipEvent │ → Spring listeners
                                └────────────────┘
```

**In one sentence**: Every second, each node randomly probes one peer via UDP PING; if unreachable even through intermediaries, it's suspected and eventually declared dead — all while every message carries piggybacked gossip updates that spread membership changes epidemically across the cluster in O(log N) rounds.

