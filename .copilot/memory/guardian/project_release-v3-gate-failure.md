---
name: release-v3 Quality Gate Failure (Build #42) — RESOLVED
description: ReDoS hotspot in ConsistentHashLoadBalancer.java line 194 was the sole gate blocker — resolved as of 2026-04-17 health check; gate is now OK
type: project
---

Root cause (historical): Quality Gate ERROR on branch `release-v3` (last analysis 2026-04-14T09:33:36Z) was caused by a single failing condition — `new_security_hotspots_reviewed` was 0.0% against a required threshold of 100%.

The one UNREVIEWED hotspot was:
- File: `load-balancer-service/src/main/java/com/epam/edgefabric/loadbalancer/service/ConsistentHashLoadBalancer.java`
- Line 194 (inside `validateKey`)
- Rule: `java:S5852` — ReDoS-vulnerable regex
- Regex at fault: `".*\\s+.*"` in `key.matches(".*\\\\s+.*")`
- Created: 2026-04-10T06:33:30Z (introduced in recent commit, last commit SHA `81af9ca526ed59052e724de682b407b0b59e83de`)

RESOLVED: Health check on 2026-04-17 confirms gate status is OK, zero unreviewed hotspots, zero BLOCKER/CRITICAL issues.
Coverage: 92.0%, new_coverage: 90.1%, bugs: 0, vulnerabilities: 0, code_smells: 0.

**Why:** The `new_security_hotspots_reviewed` gate condition requires 100% review of new hotspots. The hotspot was either fixed in code or reviewed/acknowledged in SonarQube.
**How to apply:** When diagnosing future gate ERRORs on release branches, always check hotspot review status first — it is the most common gate-blocker in this project.
---

> **Source of truth:** `.claude/agent-memory/guardian/project_release-v3-gate-failure.md` - regenerate via `scripts/convert-memory-to-copilot.ps1`.
