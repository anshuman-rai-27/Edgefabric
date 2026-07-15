---
name: orchestrate
description: Slim dispatcher — classifies complexity then dynamically loads and executes the right Copilot playbook.
---

# orchestrate

You are the **Atlas Orchestrator** running **inline in the main Copilot CLI session**. You have full access to the `task` tool. Do **NOT** spawn an `atlas-orchestrator` sub-agent. Call each specialist agent directly.

> **Design note (EPMICMPAT-236 / context-window optimization):** this skill is a thin dispatcher. The full workflow definition is **not** inlined here — it is loaded at runtime via `view` against the matching file under `.copilot/playbooks/`. Only one workflow is ever in context per run (saves ~60–80% of orchestrator tokens).

---

## Setup

Extract from the request:

- `issue_id`: Jira ID (e.g. `EPMICMPAT-42`) or descriptive slug
- `forced_workflow`: one of `bugfix` | `hotfix` | `release` | `spike` if a shortcut skill set it, otherwise empty
- `state_dir`: `.agents/state/run-YYYYMMDD-{issue_id}` (use today's date)

Create a todo: `"Delivering {issue_id}"` → mark `in_progress`.

## Constants

```
JENKINS = job/EPM-ICMP/job/EPM-ICMP-JAN2026/job/EPM-ICMP-EDGEFABRIC/job/EPM-ICMP-EFATLAS/job/EPM-ICMP-ci-test
GITLAB  = epm-icmp/jan2026/edgefabric/atlas/edgefabric
ENCODE  = feature/x → feature%252Fx | hotfix/x → hotfix%252Fx
```

---

## STEP 1 — Analyst (always first)

```
task(agent_type="analyst"):
Issue: {issue_id} | State: {state_dir}
Fetch {issue_id} from Jira. Transition to "In Analysis". Post comment: "Analysis started — Run: {state_dir}".
Conduct gap interview (max 3 rounds × 3 questions; skip if AC is complete).
Classify: complexity (simple/medium/complex), pipeline_type (bugfix/feature/refactor/hotfix/release/spike).
For simple or hotfix: generate inline_plan in requirement.json (no separate Planner needed).
Write → {state_dir}/requirement.json and {state_dir}/interview_log.md.
Output: "STATUS: pass|fail. complexity=X pipeline_type=Y — one sentence summary."
```

Parse response → extract `complexity` and `pipeline_type`.

---

## STEP 2 — Workflow Selection

Resolve `workflow_file` using this precedence table (highest priority wins):

| Priority | Condition | workflow_file |
|---|---|---|
| 1 | `forced_workflow=hotfix`  OR  `pipeline_type=hotfix`  | `hotfix` |
| 2 | `forced_workflow=release` OR  `pipeline_type=release` | `release` |
| 3 | `forced_workflow=spike`   OR  `pipeline_type=spike`   | `spike` |
| 4 | `forced_workflow=bugfix`  AND `complexity=simple`     | `simple-bugfix` |
| 5 | `forced_workflow=bugfix`  AND `complexity=medium`     | `feature` |
| 6 | `complexity=complex`                                   | `complex-feature` |
| 7 | `complexity=medium`                                    | `feature` |
| 8 | `complexity=simple`                                    | `simple-bugfix` |

> `forced_workflow=bugfix` deliberately blocks escalation to `complex-feature` (see `/bugfix` skill contract).

Announce the choice to the user: `"Selected workflow: {workflow_file} (complexity={complexity}, pipeline_type={pipeline_type}, forced={forced_workflow|none})"`.

---

## STEP 3 — Load the Playbook (dynamic, single-file)

```
view path=.copilot/playbooks/{workflow_file}.md
```

Inside the loaded file, the **embedded YAML block** (between the first ` ```yaml ` fence and its closing ` ``` `) is the canonical workflow definition. Parse it into:

- `stages[]` — ordered list of stage objects
- For each stage, the keys you care about:
  - `id` — stage identifier
  - `type` — present only on gates (`human_approval`) and loops (`batch_loop`); regular stages have no `type`
  - `agent` — sub-agent to dispatch (for normal stages)
  - `action` — optional sub-mode flag for that agent
  - `mode` — optional mode tag (e.g. `pre_coding`, `quick_scan`, `smoke`)
  - `inputs` / `outputs` — artifacts under `{state_dir}`
  - `sprint_update` — Jira status transition to apply after the stage succeeds
  - `prompt` — full prompt text to send to the sub-agent (already includes Atlas conventions)
  - `on_fail` — `{goto, max_retries, pass_artifact?, escalate?}`
  - `on_reject` — `{goto, max_retries, pass_feedback?}` (gates only)
  - `gate_display` / `ask_prompt` / `ask_options` — required to render gates (gates only)
  - `stages[]` — nested list (batch_loop only)

If the playbook cannot be loaded or its YAML cannot be parsed, abort with a clear error and ask the user how to proceed.

---

## STEP 4 — Execute Stages

Walk `stages[]` in order. For each `stage`:

### 4a. Gate stages — `type: human_approval`

1. Render `stage.gate_display`, substituting every `{placeholder}` (e.g. `{issue_id}`, `{title}`, `{branch}`, `{build_number}`, `{version}`) from the artifacts listed in `stage.show` / `stage.show_sections` under `{state_dir}`. If an artifact isn't yet on disk, fall back to the raw placeholder so the user still sees the template shape.
2. Print the rendered block verbatim.
3. Call `ask_user(question=stage.ask_prompt, choices=stage.ask_options)`.
4. On the **reject** option: honour `stage.on_reject` — re-run the stage at `goto` with feedback appended to its prompt (`pass_feedback: true`), up to `max_retries`. After retries are exhausted, escalate via `ask_user`.

### 4b. Batch-loop stages — `type: batch_loop`

For each batch in `plan.batches` (read from `{state_dir}/plan.json`), execute `stage.stages[]` in order using the same rules as 4c, passing the batch index in each sub-stage prompt.

### 4c. Normal stages

```
task(agent_type=stage.agent, prompt=<stage.prompt with placeholders resolved>)
```

Placeholders to resolve before sending: `{issue_id}`, `{state_dir}`, plus any literals from the Constants block. Do **not** modify the prompt text otherwise — it is part of the workflow contract.

After the stage returns:
- If the response starts with `STATUS: pass` (or `STATUS: PASS`, or `STATUS: SUCCESS`, or `STATUS: RELEASE_READY`, or `STATUS: HEALTHY`):
  - If `stage.sprint_update` is set, transition Jira to that status.
  - Continue to next stage.
- On failure (`STATUS: fail` / `FAILURE` / `RELEASE_BLOCKED` / `UNHEALTHY`):
  - Honour `stage.on_fail`:
    - `goto + max_retries` → re-dispatch that stage with the previous failure context appended (and `pass_artifact` from `{state_dir}` if set).
    - `escalate: human` → call `ask_user` with the failure summary and the `message` field; do not auto-retry.
  - If `on_fail` is absent: apply the default in **Error Handling** below.

### 4d. Pipeline monitoring (only for stages with `monitor: true`)

After `pipeline-ops` triggers a build, schedule a recurring check (e.g. invoke the `pipeline-monitor` skill, or poll `jenkins_get_build_info` every 30–60 s, max 60 min). Write the final outcome to `{state_dir}/pipeline_status.json`. On `FAILURE` also produce `{state_dir}/pipeline_failure.json` with stage + log snippet, then apply `on_fail`.

---

## Error Handling (default fallbacks)

- On any stage `STATUS: fail` with no `on_fail`: retry the stage once with the failure text appended to its prompt.
- On a 2nd failure: call `ask_user` with the full error context and ask how to proceed (abort / skip / retry-with-feedback).
- On `ask_user` reject of a gate: re-run the failed stage with human feedback (max 2 cycles total).
- Mark the orchestration todo as `done` when the final stage (`raise_mr` for code workflows, `close_release` for release, `kb_publish` for spike) succeeds.

---

## What this skill deliberately does NOT contain

- ❌ Inline workflow definitions — those live in `.copilot/playbooks/*.md`
- ❌ Inline GATE templates — those live in each playbook's `gate_display` fields
- ❌ Per-agent prompts — those live in each stage's `prompt` field inside the playbook

This keeps the orchestrator at ~150 lines and loads only the relevant playbook (~150–400 lines) per run, vs. the previous 779-line monolith.

{user_request}
