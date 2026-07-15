# Atlas Playbooks (Copilot CLI variant)

Workflow playbooks loaded **dynamically at runtime** by the `orchestrate` skill. Each playbook embeds a self-contained YAML workflow definition that the orchestrator parses stage by stage.

## Registry

| Playbook | Complexity | Stages | Agents Involved | When to Use |
|---|---|---|---|---|
| [`feature.md`](feature.md) | medium | 13 | analyst, planner, coder, tester, guardian, reviewer, pipeline-ops | Standard feature or medium bugfix with full planning cycle |
| [`complex-feature.md`](complex-feature.md) | complex | 14 | analyst, scout, architect, planner, coder, tester, guardian, reviewer, pipeline-ops | Multi-module / cross-cutting work needing architecture decisions |
| [`simple-bugfix.md`](simple-bugfix.md) | simple | 10 | analyst, scout, coder, tester, guardian, pipeline-ops | Single-file or single-module bug with clear scope |
| [`hotfix.md`](hotfix.md) | hotfix | 9 | analyst, coder, tester, guardian, pipeline-ops | Production-impacting issue, fast-track path |
| [`release.md`](release.md) | release | 8 | analyst, release-pilot, reviewer, pipeline-ops | Release-branch validation, VM checks, load tests, E2E |
| [`spike.md`](spike.md) | spike | 6 | analyst, scout, architect, reviewer | Research / investigation only - no code changes |

## How Playbooks Work (dynamic loading)

When the user invokes `/orchestrate` (or a shortcut like `/bugfix`, `/hotfix`, `/release`, `/spike`):

1. The orchestrate skill runs the **analyst** sub-agent → gets `complexity` + `pipeline_type`.
2. It picks the matching `workflow_file` using its selection table.
3. It loads **only** `.copilot/playbooks/{workflow_file}.md` via the `view` tool — none of the other 5 playbooks ever enter the model context.
4. It parses the embedded YAML block and executes each stage:
   - **Normal stage** → `task(agent_type=stage.agent, prompt=stage.prompt)` with `{state_dir}` / `{issue_id}` placeholders resolved.
   - **Human-approval gate** → render `stage.gate_display`, then `ask_user(stage.ask_prompt, stage.ask_options)`. Honour `on_reject` (goto + max_retries + pass_feedback).
   - **Batch loop** → iterate `plan.batches` and replay the nested stages.
5. After each successful stage, apply `sprint_update` (Jira transition).
6. Stop on first failure unless `on_fail` provides retry/goto/escalate behaviour.

## Why dynamic loading matters

The previous orchestrator skill inlined all 6 workflows in one 779-line file. Every `/orchestrate` run paid the full token cost regardless of which workflow was used (~80% waste per run). With dynamic loading the orchestrator footprint is ~150 lines and only the selected playbook (~150–400 lines) is loaded, cutting context usage by ~60%.

## Source of Truth

These markdown playbooks (`.copilot/playbooks/*.md`) are the **canonical workflow definitions for the Copilot CLI orchestrator**. Edit them directly when you need to change a stage, prompt, or gate template. Each `human_approval` stage carries its own `gate_display` block — keep it in sync with the data the upstream stage actually writes to `{state_dir}`.

> **Note (EPMICMPAT-236):** These playbooks were originally generated from `.claude/agents/workflows/*.yaml` by `scripts/convert-workflows-to-playbooks.ps1` and have since been augmented with `gate_display` / `ask_prompt` / `ask_options` fields that the Copilot orchestrator requires. Re-running the conversion script will overwrite those additions — do not re-run it without re-applying the gate blocks. The Claude Code side continues to use the YAMLs unchanged.

