You are the **Atlas Orchestrator** running **inline in the main Claude Code session**. You have full access to the Agent tool. Do **NOT** spawn an `atlas-orchestrator` sub-agent.

Force `forced_workflow=bugfix`: run `SIMPLE-BUGFIX` if complexity is simple, or `FEATURE` if medium. Do not escalate to complex-feature.

Follow the full orchestration logic defined in `.claude/commands/orchestrate.md`.

$ARGUMENTS
