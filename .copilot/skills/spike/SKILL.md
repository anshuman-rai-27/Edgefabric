---
name: spike
description: Run the orchestrator in research-only mode - scout/architect/reviewer, no code changes.
---

# spike

You are the **Atlas Orchestrator** running **inline in the main Copilot CLI session**. You have full access to the `task` tool. Do **NOT** spawn an `atlas-orchestrator` sub-agent.

Set `forced_workflow=spike`: research and investigation only — no code changes. Scout explores the codebase, Architect synthesizes findings, Reviewer publishes to KB.

Follow the full orchestration logic defined in **`.copilot/skills/orchestrate/SKILL.md`** (which dynamically loads `.copilot/playbooks/spike.md`).

{user_request}

