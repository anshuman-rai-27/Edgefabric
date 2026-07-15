# Post-Restart Node Registration RCA

## Incident Summary
After a successful deployment, the system worked as expected with all three cache nodes visible from both:
- Load Balancer: `/cache/registered-nodes`
- Service Registry: `/registry/nodes/registered-nodes`

However, after stopping and starting all Azure VMs, cluster recovery was inconsistent:
- Load Balancer sometimes showed partial/empty node list
- Service Registry endpoint sometimes returned `ECONNREFUSED`
- Re-running Jenkins pipeline restored the system

This behavior was not acceptable for normal VM reboot scenarios.

---

## Symptoms Observed
- Deployment pipeline succeeded and endpoints were healthy.
- After VM restart:
  - Cache nodes were not reliably visible in Service Registry.
  - Load Balancer did not always recover node list automatically.
  - Manual pipeline re-run was required to restore full cluster state.

---

## Root Cause
The issue was caused by **cross-VM startup timing/order**, not by build artifacts.

### Why it happened
1. Containers run with `--restart unless-stopped`, so all services auto-start on VM boot.
2. Startup across VMs is parallel and non-deterministic.
3. `service-registry` keeps node state in-memory, so after restart it starts empty.
4. Cache node registration could execute before Service Registry was ready.
5. If registration attempts were exhausted during SR cold start, nodes remained unregistered.

Result: after reboot, cluster membership was incomplete until pipeline was re-run.

---

## Options Considered

### Option 1: Java retry + frequent periodic heartbeat
- Increase registration retries.
- Add frequent scheduled re-registration from cache nodes.

**Pros**
- Fast to implement.
- Helps recover missed registration.

**Cons**
- Ongoing HTTP overhead even in healthy steady state.
- Treats symptom at app layer instead of startup-order root cause.

---

### Option 2: Infra-level strict startup ordering (VM/systemd orchestration)
- Explicitly orchestrate service startup dependencies across VMs.

**Pros**
- Can enforce deterministic order.

**Cons**
- Operationally complex.
- More brittle to maintain.

---

### Option 3 (Chosen): Container entrypoint waits for SR readiness
- Add `wait-for-sr` logic in cache-node container startup.
- Start JVM only after SR health endpoint is reachable.

**Pros**
- Directly addresses root cause.
- Deterministic reboot behavior.
- Minimal steady-state overhead.

**Cons**
- Slightly more complex container startup script.

---

## Implemented Changes

### 1) `cache-node-service/Dockerfile`
Implemented startup gate before Java boot:
- Installed `curl` in image.
- Added `wait-for-sr` script via entrypoint.
- Script behavior:
  - Derives SR health URL from `REGISTRY_URL`.
  - Polls SR health every 5 seconds (up to 60 attempts).
  - Starts JVM only when SR is reachable.
  - Exits non-zero if SR never becomes ready; Docker restart policy retries.

### 2) `cache-node-service/src/main/resources/application.properties`
Adjusted registration behavior to align with startup gate strategy:
- Startup registration retry kept modest.
- Heartbeat re-registration reduced to low-frequency safety-net usage.

### 3) `cache-node-service/src/main/java/com/epam/edgefabric/cache_node_service/NodeRegistrationManager.java`
Retained registration logic with lower operational impact:
- Startup registration remains.
- Heartbeat acts as fallback, not primary recovery path.

### 4) `Jenkinsfile`
No mandatory structural fix required for this issue.
- Existing deployment flow remains valid.
- Non-functional cleanup done for unused registration env vars.

---

## Why This Implementation Was Chosen
This solution fixes the real failure mode:
- The failure occurred at service readiness boundary during reboot.
- Therefore readiness gating must occur **before app startup**.
- By waiting for SR first, cache node registration succeeds consistently after VM restart.
- This removes dependency on manual pipeline re-runs for normal reboot recovery.

---

## Expected Behavior After Fix
After rebooting all VMs:
1. SR starts and becomes healthy.
2. Cache node containers wait until SR health is reachable.
3. JVM starts, nodes register, LB receives updated node state.
4. System recovers without re-running Jenkins pipeline.

---

## Validation Checklist
- [ ] Run pipeline once with updated image.
- [ ] Verify all endpoints show expected nodes.
- [ ] Stop/deallocate all VMs.
- [ ] Start all VMs.
- [ ] Wait for service warm-up.
- [ ] Re-check:
  - [ ] Load Balancer `/cache/registered-nodes`
  - [ ] Service Registry `/registry/nodes/registered-nodes`
- [ ] Confirm all nodes recover without pipeline rerun.

---

## Notes
- Service Registry is currently in-memory; this is acceptable with the startup gate plus low-frequency fallback.
- If stronger resilience is needed later, optional SR persistence can be evaluated separately.

