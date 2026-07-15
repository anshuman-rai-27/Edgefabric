---
name: Manual Docker Images on Azure VMs
description: All 3 Azure VMs had manual-1 tagged images at time of build #38 deploy; cleaned up during that build's post-deploy image prune
type: project
---

At the time of build #38 (Apr 6, 2026), all three VMs had `manual-1` tagged images alongside the pipeline-built `release-v3-38` images:
- ServiceRegistryVM: `service-registry:manual-1` (747MB vs 717MB pipeline)
- LoadBalancerVM: `load-balancer-service:manual-1` (486MB, same size)
- CacheNodeVM: `cache-node-service:manual-1` (740MB vs 710MB pipeline)

These were deleted during the post-deploy image cleanup step in build #38. Existence of manual images indicates out-of-band manual container deployments occurred on all 3 VMs at some point before Apr 6.

**Why:** Larger size of manual images (30-60MB bigger than pipeline builds) suggests they may have been built without optimized layers or may include additional tooling. The manual deployments may have left containers running with different env var configurations before the pipeline overrode them.

**How to apply:** If cache-node-1 is missing again after a build failure and no new successful deploy has run, suspect that a manual-1 container may have been started manually with wrong env vars (e.g., NODE_HOST=localhost). Check `docker ps` on CacheNodeVM to confirm running container image tags.
---

> **Source of truth:** `.claude/agent-memory/devops-specialist/project_manual_images.md` - regenerate via `scripts/convert-memory-to-copilot.ps1`.
