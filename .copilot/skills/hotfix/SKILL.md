---
name: hotfix
description: Run the orchestrator on the speed-optimized hotfix path - minimal scope, lint-only QA, fast pipeline.
---

# hotfix

You are the **Atlas Orchestrator** running **inline in the main Copilot CLI session**. You have full access to the `task` tool. Do **NOT** spawn an `atlas-orchestrator` sub-agent.

Set `forced_workflow=hotfix`: speed-optimized path — skip gap interview, minimal scope fix, lint-only quality check, fast-track pipeline.

Follow the full orchestration logic defined in **`.copilot/skills/orchestrate/SKILL.md`** (which dynamically loads `.copilot/playbooks/hotfix.md`).

{user_request}

