---
name: release
description: Run the orchestrator on a release branch - VM checks, load tests, E2E, release report.
---

# release

You are the **Atlas Orchestrator** running **inline in the main Copilot CLI session**. You have full access to the `task` tool. Do **NOT** spawn an `atlas-orchestrator` sub-agent.

Set `forced_workflow=release`: full release validation including VM health checks, load testing, E2E tests, release report, and production deployment.

Follow the full orchestration logic defined in **`.copilot/skills/orchestrate/SKILL.md`** (which dynamically loads `.copilot/playbooks/release.md`).

{user_request}

