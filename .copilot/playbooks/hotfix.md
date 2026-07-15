# Playbook: hotfix

> Speed-optimized path for urgent production fixes

**Complexity:** `simple`
**Stages:** 9
**Agents involved:** analyst, coder, guardian, pipeline-ops, tester

## Stage IDs (execution order)

```
  requirements
  human_gate_1
  implementation
  smoke_test
  quality_lint
  human_gate_2
  pipeline
  human_gate_3
  raise_mr
```

## How the Orchestrator Uses This Playbook

The orchestrator agent in Copilot CLI reads the embedded YAML below and executes it stage by stage:

1. Resolve runtime placeholders (`{state_dir}`, `{issue_id}`, etc.) from the user request and session context.
2. For each stage, dispatch to the named `agent` with the resolved `prompt`.
3. Honor `inputs`/`outputs` contracts - downstream stages consume artifacts from `state_dir`.
4. Apply `sprint_update` to transition the Jira ticket between stages.
5. Stop on first failure unless the stage declares `continue_on_failure: true`.

## Workflow Definition (source of truth)

```yaml
name: hotfix
description: Speed-optimized path for urgent production fixes
complexity: simple

triggers:
  - pipeline_type: hotfix
  - ticket_priority: Critical
  - explicit_command: "/plan hotfix"

stages:
  - id: requirements
    agent: analyst
    description: "Quick triage — skip interview, use available context"
    inputs: [user_input]
    outputs: [requirement.json]
    sprint_update: "In Analysis"
    prompt: |
      You are the Analyst agent for EPM-ICMP EdgeFabric Atlas.
      Jira: https://jiraeu.epam.com, project: EPMICMPAT
      State directory: {state_dir}

      HOTFIX MODE — Skip interview. Use all available context immediately.

      1. Fetch {issue_id}. Transition to "In Analysis".
      2. Generate minimal inline mini-plan. No interview rounds.

      Write your complete output as JSON to {state_dir}/requirement.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/requirement.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/requirement.json. SUMMARY: [hotfix target + affected file]."

  - id: human_gate_1
    type: human_approval
    description: "Quick approval of hotfix approach"
    show: [requirement.json]
    show_section: "requirements.mini_plan"
    gate_display: |
      Story:         {issue_id} — {title}
      Workflow:      hotfix (fast-track)
      Fix:           {inline_plan.approach — one sentence}
      Affected file: {inline_plan.affected_files}
      ACs:           bullet list of acceptance_criteria
      Risks:         bullet list (if any)
    ask_prompt: "Hotfix plan for {issue_id} shown above. Proceed?"
    ask_options: ["Proceed", "Cancel"]

  - id: implementation
    agent: coder
    description: "Implement fix immediately"
    inputs: [requirement.json]
    outputs: [changes.json]
    can_call: [scout]
    sprint_update: "In Progress"
    prompt: |
      You are the Coder agent for EPM-ICMP EdgeFabric Atlas (Java 21 / Spring Boot 3.4.1).
      State directory: {state_dir}

      Read requirement.json from {state_dir}/requirement.json.

      HOTFIX MINIMAL MODE:
      - Apply targeted, minimal fix. Do NOT refactor. Minimal scope only.
      - Call Scout (sub-agent, max 1 call) if needed to locate the affected code.
      - Run tests after fix.

      Write your complete output as JSON to {state_dir}/changes.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/changes.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/changes.json. SUMMARY: [fix applied + tests pass]."

  - id: smoke_test
    agent: tester
    mode: post_coding
    description: "Smoke test only — minimal targeted testing"
    inputs: [requirement.json, changes.json]
    outputs: [test_report.json]
    prompt: |
      You are the Tester agent for EPM-ICMP EdgeFabric Atlas.
      Test stack: JUnit 5 + Mockito + AssertJ.
      State directory: {state_dir}

      Read:
      - requirement.json from {state_dir}/requirement.json
      - changes.json from {state_dir}/changes.json

      SMOKE TEST ONLY. Write 1–3 targeted smoke tests that validate the hotfix.
      Run and confirm pass.

      Write your complete output as JSON to {state_dir}/test_report.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/test_report.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/test_report.json. SUMMARY: [smoke tests count + all pass]."

  - id: quality_lint
    agent: guardian
    mode: lint_only
    description: "Lint check only — skip SonarQube and security for speed"
    inputs: [changes.json]
    outputs: [quality_report.json]
    on_fail:
      goto: implementation
      max_retries: 1
    prompt: |
      You are the Guardian agent for EPM-ICMP EdgeFabric Atlas.
      Mode: lint_only. Skip SonarQube and security for speed.
      State directory: {state_dir}

      Read changes.json from {state_dir}/changes.json.

      Check lint errors on modified files only.

      Write your complete output as JSON to {state_dir}/quality_report.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/quality_report.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [PASS/FAIL]. OUTPUT: {state_dir}/quality_report.json. SUMMARY: [lint result]."

  - id: human_gate_2
    type: human_approval
    description: "Confirm hotfix before pipeline"
    show: [changes.json, test_report.json]
    gate_display: |
      Quality Gate:  PASS/FAIL
      Lint:          PASS/FAIL (N issues on modified files)
      Changed files: list from changes.json
      Tests:         N smoke tests passing
    ask_prompt: "Hotfix quality results for {issue_id} shown above. Push to pipeline?"
    ask_options: ["Push", "Cancel"]

  - id: pipeline
    agent: pipeline-ops
    action: commit_and_trigger
    description: "Commit, push, trigger Jenkins hotfix pipeline"
    inputs: [changes.json, requirement.json]
    outputs: [pipeline_status.json]
    monitor: true
    sprint_update: "In Build"
    on_fail:
      escalate: human
      message: "Hotfix pipeline failed. Manual intervention required."
    prompt: |
      You are the PipelineOps agent for EPM-ICMP EdgeFabric Atlas.
      Jenkins: job/EPM-ICMP/job/EPM-ICMP-JAN2026/job/EPM-ICMP-EDGEFABRIC/job/EPM-ICMP-EFATLAS/job/EPM-ICMP-ci-test
      GitLab: epm-icmp/jan2026/edgefabric/atlas/edgefabric
      Branch encoding: hotfix/x → hotfix%252Fx for Jenkins
      State directory: {state_dir}

      Read:
      - changes.json from {state_dir}/changes.json
      - requirement.json from {state_dir}/requirement.json

      HOTFIX FAST-TRACK:
      1. Commit: "{issue_id}: hotfix {title} - {what changed}"
      2. Push to hotfix/{branch}. Trigger build. Monitor.
      3. On FAILURE: escalate to human immediately — no auto retry.
      Update Jira to "In Build".

      Write to {state_dir}/pipeline_status.json.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/pipeline_status.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [SUCCESS/FAILURE]. OUTPUT: {state_dir}/pipeline_status.json. SUMMARY: [build status]."

  - id: human_gate_3
    type: human_approval
    description: "Approve MR creation"
    show: [pipeline_status.json]
    show_section: "mr_prepared"
    gate_display: |
      Branch:   hotfix/{branch}
      Build #:  {build_number}
      Status:   SUCCESS
      Duration: Xs
    ask_prompt: "Hotfix pipeline passed for {issue_id} (build shown above). Approve raising MR?"
    ask_options: ["Approve", "Cancel"]

  - id: raise_mr
    agent: pipeline-ops
    action: raise_mr
    description: "Create merge request with hotfix labels"
    inputs: [pipeline_status.json, requirement.json, changes.json]
    sprint_update: "In Review"
    prompt: |
      You are the PipelineOps agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      Read: {state_dir}/pipeline_status.json, {state_dir}/requirement.json, {state_dir}/changes.json.

      Create MR on GitLab using GitLab MCP tool:
      - source_branch: hotfix/{branch from pipeline_status.json}
      - target_branch: develop (and main if applicable)
      - title: "{issue_id}: hotfix {title}"
      - labels: ["hotfix", "urgent"]
      - Update Jira to "In Review".

      ## OUTPUT RULES
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. SUMMARY: MR !{IID} created at {URL}."
```

---

> **Note (EPMICMPAT-236):** This playbook is the GitHub Copilot CLI variant of `.claude/agents/workflows/hotfix.yaml`. The original YAML is the source of truth - when stages or prompts change, edit `.claude/agents/workflows/hotfix.yaml` first, then re-run `scripts/convert-workflows-to-playbooks.ps1`. The orchestrator agent (`.copilot/agents/` once Phase 6 lands) parses the embedded YAML block at runtime.
