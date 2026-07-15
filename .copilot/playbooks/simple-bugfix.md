# Playbook: simple-bugfix

> Fast path for simple, well-understood bug fixes

**Complexity:** `simple`
**Stages:** 10
**Agents involved:** analyst, coder, guardian, pipeline-ops, scout, tester

## Stage IDs (execution order)

```
  requirements
  human_gate_1
  scout_quick
  implementation
  regression_test
  quality_quick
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
name: simple-bugfix
description: Fast path for simple, well-understood bug fixes
complexity: simple

triggers:
  - complexity: simple
  - pipeline_type: bugfix

stages:
  - id: requirements
    agent: analyst
    description: "Fetch ticket, triage as simple, generate inline mini-plan"
    inputs: [user_input]
    outputs: [requirement.json]
    sprint_update: "In Analysis"
    prompt: |
      You are the Analyst agent for EPM-ICMP EdgeFabric Atlas.
      Jira: https://jiraeu.epam.com, project: EPMICMPAT
      State directory: {state_dir}

      1. Fetch issue {issue_id} (or analyze user description if no Jira ID).
      2. Classify as simple bugfix — confirm single-file, clear fix, no architectural impact.
      3. Transition ticket to "In Analysis".
      4. Run at most 1 interview round (max 3 focused questions). Skip if context is complete.
      5. Generate inline mini-plan under `inline_plan`.
      6. Write your complete output as JSON to {state_dir}/requirement.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/requirement.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/requirement.json. SUMMARY: [bug classification + affected file]."

  - id: human_gate_1
    type: human_approval
    description: "Approve mini-plan before execution"
    show: [requirement.json]
    show_section: "requirements.mini_plan"
    gate_display: |
      Story:      {issue_id} — {title}
      Complexity: simple | Workflow: simple-bugfix
      Affected:   list files from inline_plan.affected_files
      Fix:        one-sentence description from inline_plan.approach
      ACs:        bullet list of acceptance_criteria
      Risks:      bullet list of risks (if any)
    ask_prompt: "Plan for {issue_id} shown above. Approve execution?"
    ask_options: ["Approve", "Reject with feedback"]
    on_reject:
      goto: requirements
      max_retries: 1
      pass_feedback: true

  - id: scout_quick
    agent: scout
    description: "Quick codebase check on affected files"
    inputs: [requirement.json]
    outputs: [context_map.json]
    prompt: |
      You are the Scout agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      Read requirement.json from {state_dir}/requirement.json.
      Focus on: requirement.affected_files_hint. Max 5 files.

      1. Locate the affected file(s) in the codebase.
      2. Read the relevant method(s) — confirm the bug exists (or is already patched).
      3. Map any callers or dependents that might be affected by a fix.
      4. Note existing test file location and test patterns for the affected class.

      Write your findings as JSON to {state_dir}/context_map.json using Bash (e.g., cat <<'EOF' > file).

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/context_map.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/context_map.json. SUMMARY: [bug confirmed/not found + file path]."

  - id: implementation
    agent: coder
    description: "Implement the fix"
    inputs: [requirement.json, context_map.json]
    outputs: [changes.json]
    can_call: [scout]
    sprint_update: "In Progress"
    prompt: |
      You are the Coder agent for EPM-ICMP EdgeFabric Atlas (Java 21 / Spring Boot 3.4.1).
      State directory: {state_dir}

      Read inputs:
      - requirement.json from {state_dir}/requirement.json
      - context_map.json from {state_dir}/context_map.json

      Atlas coding rules:
      - @Component/@Service/@Repository Spring patterns, SLF4J (@Slf4j), Lombok
      - LRU hot path: NEVER add locks. Respect isInList() guard in LRUEvictionStrategy.
      - Do NOT modify test files. Do NOT add Maven dependencies without justification.

      1. Run failing tests first to confirm they fail (skip if context_map says bug already fixed).
      2. Implement the minimal fix to satisfy the acceptance criteria.
      3. Run relevant tests after each change — confirm they pass. Max 2 Scout calls if needed.
      4. If the bug is already fixed, document that in changes.json with reason: "already_resolved".

      Write your complete output as JSON to {state_dir}/changes.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/changes.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/changes.json. SUMMARY: [fix applied or already_resolved + tests passing]."
      - Do NOT include code snippets in your response text.

  - id: regression_test
    agent: tester
    description: "Add regression test for the bug"
    mode: post_coding
    inputs: [requirement.json, changes.json]
    outputs: [test_report.json]
    prompt: |
      You are the Tester agent for EPM-ICMP EdgeFabric Atlas.
      Test stack: JUnit 5 + Mockito + AssertJ.
      State directory: {state_dir}

      Read inputs:
      - requirement.json from {state_dir}/requirement.json
      - changes.json from {state_dir}/changes.json

      1. Check if regression tests for this bug already exist — grep the test file found in context_map.
      2. If tests already exist and cover the ACs: document them in test_report.json, no new tests needed.
      3. If missing: write 1–3 regression tests that protect against this bug recurring.
         Match existing test class conventions. Run and confirm all tests pass.

      Write your complete output as JSON to {state_dir}/test_report.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/test_report.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/test_report.json. SUMMARY: [tests written/existing + all pass]."

  - id: quality_quick
    agent: guardian
    description: "Quick quality check — lint plus basic coverage"
    mode: quick_scan
    inputs: [changes.json, test_report.json]
    outputs: [quality_report.json]
    sprint_update: "In Code Review"
    on_fail:
      goto: implementation
      max_retries: 1
    prompt: |
      You are the Guardian agent for EPM-ICMP EdgeFabric Atlas.
      Mode: quick_scan (lint + basic coverage — skip full SonarQube re-scan for speed).
      State directory: {state_dir}

      Read inputs:
      - changes.json from {state_dir}/changes.json
      - test_report.json from {state_dir}/test_report.json

      Fetch the current SonarQube baseline yourself using your SonarQube MCP tools (sonar_get_metrics, sonar_quality_gate) before running analysis.

      1. Check lint violations on modified files only.
      2. Verify test coverage on modified files meets >= 80% threshold.
      3. If changes.json shows no code delta (already_resolved): gate = PASS, note the reason.

      Write your complete output as JSON to {state_dir}/quality_report.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/quality_report.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [PASS/FAIL]. OUTPUT: {state_dir}/quality_report.json. SUMMARY: [verdict + issue count if any]."

  - id: human_gate_2
    type: human_approval
    description: "Review changes before pipeline"
    show: [changes.json, quality_report.json, test_report.json]
    gate_display: |
      Quality Gate:  PASS/FAIL
      Coverage:      X% on modified files (threshold: 80%)
      Issues:        N blocking | N warnings
      Changed files: list from changes.json
      SonarQube:     GREEN/RED
    ask_prompt: "Quality gate results for {issue_id} shown above. Approve pipeline trigger?"
    ask_options: ["Approve", "Reject with feedback"]
    on_reject:
      goto: implementation
      max_retries: 1
      pass_feedback: true

  - id: pipeline
    agent: pipeline-ops
    action: commit_and_trigger
    description: "Commit, push, trigger Jenkins pipeline"
    inputs: [changes.json, requirement.json]
    outputs: [pipeline_status.json]
    monitor: true
    sprint_update: "In Build"
    on_fail:
      goto: pipeline
      max_retries: 1
      pass_artifact: pipeline_failure.json
    prompt: |
      You are the PipelineOps agent for EPM-ICMP EdgeFabric Atlas.
      Jenkins: job/EPM-ICMP/job/EPM-ICMP-JAN2026/job/EPM-ICMP-EDGEFABRIC/job/EPM-ICMP-EFATLAS/job/EPM-ICMP-ci-test
      GitLab: epm-icmp/jan2026/edgefabric/atlas/edgefabric
      Branch encoding: feature/x → feature%252Fx for Jenkins
      State directory: {state_dir}

      Read inputs:
      - requirement.json from {state_dir}/requirement.json
      - changes.json from {state_dir}/changes.json

      This is a REAL pipeline trigger — use Bash for git operations and Jenkins MCP for build trigger.

      1. Create branch: git checkout -b feature/{issue_id}-{slug}
      2. Stage ONLY files listed in changes.json — never run git add .
      3. Commit: "{issue_id}: {title} - {concise description of what was changed}"
      4. Push: git push origin feature/{issue_id}-{slug}
      5. Trigger Jenkins build using Jenkins MCP tool (double-encode branch name).
      6. Monitor build until SUCCESS or FAILURE (poll every 30s, max 60 min).
      7. On FAILURE: extract stage name and log snippet, classify error type.
      8. Update Jira to "In Build".

      Write your complete output as JSON to {state_dir}/pipeline_status.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/pipeline_status.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [SUCCESS/FAILURE]. OUTPUT: {state_dir}/pipeline_status.json. SUMMARY: [build # + branch + status]."

  - id: human_gate_3
    type: human_approval
    description: "Approve MR creation"
    show: [pipeline_status.json]
    show_section: "mr_prepared"
    gate_display: |
      Branch:      {branch}
      Build #:     {build_number}
      Status:      SUCCESS
      Duration:    Xs
    ask_prompt: "Pipeline passed for {issue_id} (build shown above). Approve raising MR?"
    ask_options: ["Approve", "Cancel"]

  - id: raise_mr
    agent: pipeline-ops
    action: raise_mr
    description: "Create merge request"
    inputs: [pipeline_status.json, requirement.json, changes.json]
    sprint_update: "In Review"
    prompt: |
      You are the PipelineOps agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      Read: {state_dir}/pipeline_status.json, {state_dir}/requirement.json, {state_dir}/changes.json

      Create MR on GitLab using GitLab MCP tool:
      - source_branch: {branch from pipeline_status.json}
      - target_branch: develop
      - title: "{issue_id}: {title}"
      - description: include AC checklist, files changed, test results, quality gate status, Jira link
      - Update Jira to "In Review".

      ## OUTPUT RULES
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. SUMMARY: MR !{IID} created at {URL}."
```

---

> **Note (EPMICMPAT-236):** This playbook is the GitHub Copilot CLI variant of `.claude/agents/workflows/simple-bugfix.yaml`. The original YAML is the source of truth - when stages or prompts change, edit `.claude/agents/workflows/simple-bugfix.yaml` first, then re-run `scripts/convert-workflows-to-playbooks.ps1`. The orchestrator agent (`.copilot/agents/` once Phase 6 lands) parses the embedded YAML block at runtime.
