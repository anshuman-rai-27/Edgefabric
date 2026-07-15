# Pipeline Ops (DevOps) Memory

- [Cache Node Registration Bug](project_cache_node_registration.md) — Recurring cache-node-1 missing from SR/LB: root cause is `NodeRegistrationManager` re-registering with `localhost` host instead of `NODE_HOST` env var after SWIM convergence
- [Manual image tags on CacheNodeVM/ServiceRegistryVM/LBvm](project_manual_images.md) — `manual-1` tagged images exist alongside pipeline images; evidence of out-of-band manual deployments on all 3 VMs
---

> **Source of truth:** `.claude/agent-memory/devops-specialist/MEMORY.md` - regenerate via `scripts/convert-memory-to-copilot.ps1`.
