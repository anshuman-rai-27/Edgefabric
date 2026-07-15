---
name: Cache Node Registration Bug
description: Recurring issue where cache-node-1 fails to appear in SR/LB registered nodes list; confirmed root cause and evidence from Jenkins builds
type: project
---

cache-node-1 intermittently absent from SR and LB registered nodes. Confirmed in build #37 (Apr 6 FAILURE) and suspected post-build #38 (Apr 6 SUCCESS, last successful deploy).

Root cause: After initial registration with correct host `172.16.0.5`, the `NodeRegistrationManager` performs a subsequent re-registration that overwrites with `localhost` — visible in SR logs from build #37: "Updated node 'node-1' registration to localhost:8081". This overwrites the correct host, causing the SWIM_ADVERTISE_ADDRESS to mismatch the registered host, and the LB receives `localhost` which it cannot route to.

Build #37 SR logs show all 3 nodes registered correctly first, then node-1 was deregistered and re-registered at `localhost:8081`. Only node-2 and node-3 ended up in the registered list.

Build #38 succeeded by coincidence — the 10s SWIM convergence window happened to complete before the re-registration race condition triggered.

**Why:** `NodeRegistrationManager` warns "NODE_HOST is 'localhost' - attempting auto-detection" in test logs (line 5058-5060 of build #38). In production, NODE_HOST env var is set correctly to `172.16.0.5`, but there appears to be a secondary registration call (possibly from SWIM convergence callback) that uses a different code path that doesn't read `NODE_HOST`.

**How to apply:** When diagnosing cache-node registration issues, check the SR logs for "Updated node 'node-1' registration to localhost" — this is the smoking gun. Delegate to `/code` to fix `NodeRegistrationManager` to always use `NODE_HOST` env var (never fall back to `localhost`) for re-registration calls triggered by SWIM events.
---

> **Source of truth:** `.claude/agent-memory/devops-specialist/project_cache_node_registration.md` - regenerate via `scripts/convert-memory-to-copilot.ps1`.
