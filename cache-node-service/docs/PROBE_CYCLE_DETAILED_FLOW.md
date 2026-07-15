# Probe Cycle — Detailed Flow (Two-Thread Model)

---

## The Two Independent Threads on Every Cache Node

The SWIM protocol runs on **two separate threads** — not a single loop doing everything. Understanding this distinction is critical.

### Thread 1: `swim-udp-receiver` (PASSIVE — always listening)

This is `UdpTransport.receiveLoop()`. It runs in an infinite loop, **blocking on `socket.receive()`**. The moment a UDP packet arrives, it:

1. Decodes the packet → `SwimMessage`
2. Dispatches to `MessageHandler.handleMessage()`
3. Goes back to blocking on `socket.receive()`

**This thread handles:**
- Incoming **PING** → immediately sends back an **ACK** (no waiting, no batching)
- Incoming **ACK** → completes the `CompletableFuture` that the probe cycle is waiting on
- Incoming **PING_REQ** → immediately pings the target, and if target responds, forwards ACK back to requester

**There is NO "check for indirect-PING requests" step in the probe cycle.** The receiver thread handles PING_REQs instantly as they arrive, independent of the probe cycle.

### Thread 2: `swim-probe-scheduler` (ACTIVE — fires every 1 second)

This runs `probeCycle()` on a fixed schedule. It is the only thing that runs "every second."

---

## Probe Cycle — Step by Step (`probeCycle()`)

```
probeCycle() — runs every 1000ms
│
│ STEP 1: Check suspicion timers → mark expired as DEAD
│ ════════════════════════════════════════════════════
│   for each expired timer:
│     - membershipList.markDead(nodeId)
│     - piggybackQueue.enqueue(DEAD update)    ← so gossip spreads the death news
│     - publish MEMBER_DEAD event              ← notifies Service Registry listener
│
│ STEP 2: Garbage-collect old DEAD/LEFT entries
│ ════════════════════════════════════════════════════
│   - remove members that have been DEAD/LEFT for > 30 seconds
│   - prevents membership table from growing forever
│
│ STEP 3: Pick next probe target
│ ════════════════════════════════════════════════════
│   - getNextProbeTarget() → round-robin through shuffled active peers
│   - if NO target (alone in cluster) → try singleton rejoin, then RETURN
│
│ STEP 4: Direct Probe (PING → wait for ACK)
│ ════════════════════════════════════════════════════
│   - generate sequence number (e.g., seq=42)
│   - grab piggyback updates from queue (gossip to spread)
│   - create PING message with piggyback
│   - register CompletableFuture in pendingAcks map for seq=42
│   - send PING via UDP to target
│   - BLOCK and wait up to 500ms for the future to complete
│     │
│     ├── ACK received (receiver thread completes the future) → SUCCESS, RETURN
│     │
│     └── 500ms timeout → continue to Step 5
│
│ STEP 5: Indirect Probe (PING_REQ → wait for forwarded ACK)
│ ════════════════════════════════════════════════════
│   - pick up to 3 random intermediaries (excluding the target)
│   - generate ONE sequence number (e.g., seq=43)
│   - register ONE CompletableFuture for seq=43
│   - send PING_REQ to each intermediary (all carry same seq=43)
│   - BLOCK and wait up to 1000ms for ANY one ACK
│     │
│     │  Meanwhile, on each intermediary (their receiver thread):
│     │    - receives PING_REQ → sends its own PING to target
│     │    - if target responds → forwards ACK back with seq=43
│     │
│     ├── ANY forwarded ACK arrives → SUCCESS, RETURN
│     │
│     └── 1000ms timeout → continue to Step 6
│
│ STEP 6: Mark SUSPECT (all probes failed)
│ ════════════════════════════════════════════════════
│   - membershipList.markSuspect(target)
│   - piggybackQueue.enqueue(SUSPECT update)
│   - suspicionTimer.startTimer(target, clusterSize)
│   - publish MEMBER_SUSPECTED event
│
│ ── END OF CYCLE ──
│ (next cycle fires in ~1000ms minus time spent above)
```

---

## The Receiver Thread — What Happens When Messages Arrive (anytime)

This is NOT part of the probe cycle. It runs **continuously and independently**:

```
receiveLoop() — always running, blocking on socket.receive()
│
│ Packet arrives → decode → SwimMessage
│
├── Type = PING
│     1. Process sender's piggyback gossip (apply membership updates)
│     2. If sender is unknown → add to membership list
│     3. Grab my own piggyback updates from queue
│     4. Send ACK immediately back to sender (same seq number)
│     └── Back to blocking on socket.receive()
│
├── Type = ACK
│     1. Process sender's piggyback gossip
│     2. Look up pendingAcks[sequenceNumber]
│     3. Complete the CompletableFuture → unblocks the waiting probe cycle
│     └── Back to blocking on socket.receive()
│
└── Type = PING_REQ
      1. Process sender's piggyback gossip
      2. Send a NEW PING to the target node (with fresh seq number)
      3. Wait async for target's ACK (up to probeTimeout)
         ├── Target responds → forward ACK to original requester (original seq)
         └── Target silent → do nothing (requester will timeout on their own)
      └── Back to blocking on socket.receive()
```

---

## How the Two Threads Interact

The bridge between the two threads is the `pendingAcks` map:

```
ConcurrentHashMap<Long, CompletableFuture<SwimMessage>> pendingAcks
```

```
  probe-scheduler thread                         receiver thread
  ──────────────────────                         ───────────────
  1. creates CompletableFuture
  2. puts it in pendingAcks[seq=42]
  3. sends PING via UDP ─────────────────────>   (packet goes over network)
  4. calls future.get(500ms)  ← BLOCKS
                                                  (ACK packet arrives)
                                                  1. decodes ACK
                                                  2. looks up pendingAcks[seq=42]
                                                  3. calls future.complete(ack)
  5. future returns ← UNBLOCKED                        │
  6. probe succeeded!                                   │
```

---

## Common Misconceptions Corrected

### ❌ "The probe cycle checks for incoming PING_REQs"
**Reality:** PING_REQs are handled instantly by the receiver thread whenever they arrive. The probe cycle never touches them.

### ❌ "ACKs are batched and sent during the probe cycle"
**Reality:** When your node receives a PING, it sends the ACK **immediately** in the receiver thread — right then and there. There is no "pending ACK queue" for responses.

### ❌ "The probe cycle does 4 tasks: PING + handle PING_REQs + check timers + send ACKs"
**Reality:** The probe cycle does exactly 6 steps: expire timers → cleanup → pick target → direct probe → indirect probe → mark suspect. Everything else (handling incoming PINGs, sending ACKs, processing PING_REQs) runs on the receiver thread, independently, all the time.

---

## Revised Correct Understanding

### Every second (probe-scheduler thread — ACTIVE):
1. **Expire suspicion timers** → mark as DEAD, enqueue gossip
2. **Garbage-collect** old DEAD/LEFT entries (>30s old)
3. **Pick one target** → round-robin shuffled
4. **Direct probe** → PING, wait 500ms for ACK
5. **If failed: Indirect probe** → PING_REQ to 3 peers, wait 1s for forwarded ACK
6. **If still failed: Mark SUSPECT** → start suspicion timer, enqueue gossip

### All the time (receiver thread — REACTIVE):
- **PING arrives** → immediately reply ACK (+ process gossip, + share gossip)
- **ACK arrives** → unblock the waiting probe cycle
- **PING_REQ arrives** → immediately ping the target on behalf of requester, forward ACK if received

---

## Timeline Example: 3-Node Cluster (A, B, C)

```
Time    Node A (probe-scheduler)          Node A (receiver)          Node B            Node C
─────   ────────────────────────          ─────────────────          ────────          ────────
0.0s    [probe cycle starts]
        step1: no expired timers
        step2: no dead to clean
        step3: picks B as target
        step4: PING(seq=1) → B
                                                                     receives PING
                                                                     sends ACK(1)→A
                                          receives ACK(seq=1)
        step4: ACK received! B is alive.
        [probe cycle done — took ~5ms]

                                          receives PING from C       ...              PING(seq=7)→A
                                          → sends ACK back to C                       [C's probe cycle]

0.5s    [idle, waiting for next cycle]    [blocking on receive()]

1.0s    [probe cycle starts]
        step1: no expired timers
        step2: no dead to clean
        step3: picks C as target
        step4: PING(seq=2) → C
        ... C is down! No response ...
        step4: 500ms timeout!
        step5: indirect probe
          PING_REQ(seq=3,target=C) → B
                                                                     receives PING_REQ
                                                                     PING(seq=88)→C
                                                                     ... C still down ...
                                                                     timeout, no forward
        step5: 1000ms timeout!
        step6: markSuspect(C)
               enqueue SUSPECT gossip
               start suspicion timer(C)
        [probe cycle done — took ~1500ms]

2.5s    [next probe cycle]
        step1: C's timer not yet expired (need ~6.3s)
        step3: picks B (C still active but suspect)
        step4: PING(seq=4,piggyback=[C:SUSPECT]) → B
                                                                     receives PING
                                                                     applies gossip: C is SUSPECT
                                                                     sends ACK(4)→A

~8.3s   [probe cycle]
        step1: C's suspicion timer EXPIRED!
               markDead(C), enqueue DEAD gossip
               publish MEMBER_DEAD event
        step3: picks B
        step4: PING(seq=9,piggyback=[C:DEAD]) → B
                                                                     receives PING
                                                                     applies gossip: C is DEAD
```

---

## Summary Table

| Concern | Where it happens | When | Triggered by |
|---|---|---|---|
| Pick target + PING | probe-scheduler thread | Every 1 second | Timer schedule |
| Indirect PING_REQ (sending) | probe-scheduler thread | Only if direct PING fails | Probe cycle step 5 |
| Handling incoming PING_REQ | receiver thread | Anytime a packet arrives | UDP packet |
| Sending ACK back | receiver thread | Instantly on PING receipt | UDP packet |
| Completing ACK futures | receiver thread | Instantly on ACK receipt | UDP packet |
| Expiring suspicion timers | probe-scheduler thread | Start of every cycle | Timer schedule |
| Gossip spreading | Both threads | Every message (PING/ACK/PING_REQ) | Piggyback on all messages |

