# Playbook: complex-feature

> Full path with architecture phase for complex high-risk changes

**Complexity:** `complex`
**Stages:** 14
**Agents involved:** analyst, architect, guardian, pipeline-ops, planner, reviewer, scout, tester

## Stage IDs (execution order)

```
  requirements
  deep_research
  architecture
  planning
  review_plan
  human_gate_1
  kb_publish
  execution_loop
  coverage_tests
  quality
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
name: complex-feature
description: Full path with architecture phase for complex high-risk changes
complexity: complex

triggers:
  - complexity: complex

stages:
  - id: requirements
    agent: analyst
    description: "Thorough requirements with full interview"
    inputs: [user_input]
    outputs: [requirement.json]
    sprint_update: "In Analysis"
    prompt: |
      You are the Analyst agent for EPM-ICMP EdgeFabric Atlas.
      Jira: https://jiraeu.epam.com, project: EPMICMPAT
      State directory: {state_dir}

      1. Fetch {issue_id} — full details including linked issues and comments.
      2. Transition to "In Analysis".
      3. Conduct full gap interview — max 3 rounds, max 3 questions each.
      4. Classify as complex. Document ALL assumptions explicitly.

      Write your complete output as JSON to {state_dir}/requirement.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/requirement.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/requirement.json. SUMMARY: [one sentence]."

  - id: deep_research
    agent: scout
    description: "Deep codebase research before architecture"
    inputs: [requirement.json]
    outputs: [context_maps/exploration_1.json, context_maps/exploration_2.json, context_maps/exploration_3.json]
    prompt: |
      You are the Scout agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      Read requirement.json from {state_dir}/requirement.json.

      Run 3 targeted research queries:
      1. "existing_patterns": Find how similar functionality is implemented. Identify reusable patterns.
      2. "affected_components": Map all files/classes that will need to change. Trace dependency chain impact.
      3. "test_structure": Find test directory layout, test patterns, fixture conventions for affected modules.

      Write findings as JSON using Bash (e.g., cat <<'EOF' > file) to:
      - {state_dir}/context_maps/exploration_1.json (existing_patterns)
      - {state_dir}/context_maps/exploration_2.json (affected_components)
      - {state_dir}/context_maps/exploration_3.json (test_structure)

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/context_maps/ files.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/context_maps/. SUMMARY: [key patterns found + files affected count]."

  - id: architecture
    agent: architect
    description: "Make design decisions, identify risks, draft ADRs"
    inputs: [requirement.json, context_maps/]
    outputs: [architecture.json]
    can_call: [scout]
    prompt: |
      You are the Architect agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      Read:
      - requirement.json from {state_dir}/requirement.json
      - context_maps/ from {state_dir}/context_maps/

      1. Query KB for prior ADRs relevant to this change.
      2. Evaluate >= 2 options per major design decision.
      3. Select recommended option with justification. Score confidence (0.0–1.0).
      4. Identify technical/integration/operational risks with severity and mitigation.
      5. Draft ADRs for significant new patterns.
      6. Max 5 major decisions. Max 2 Scout sub-agent calls.

      Write your complete output as JSON to {state_dir}/architecture.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/architecture.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/architecture.json. SUMMARY: [decisions count + key recommendation]."

  - id: planning
    agent: planner
    description: "Detailed task decomposition with architecture guidance"
    inputs: [requirement.json, architecture.json, context_maps/]
    outputs: [plan.json]
    can_call: [scout]
    prompt: |
      You are the Planner agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      Read:
      - requirement.json from {state_dir}/requirement.json
      - architecture.json from {state_dir}/architecture.json
      - context_maps/ from {state_dir}/context_maps/

      1. Call Scout (sub-agent, max 3 calls) to verify file paths.
      2. Group tasks into phases (TDD Setup → Implementation → QA).
      3. TDD ordering: test tasks MUST precede implementation tasks.
      4. Assign to: tester (pre/post_coding/verification) or coder.
      5. Self-score completeness/granularity/testability >= 0.7.

      Write your complete output as JSON to {state_dir}/plan.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/plan.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/plan.json. SUMMARY: [task count + phases + self_score]."

  - id: review_plan
    agent: reviewer
    description: "Validate plan against requirements and architecture"
    inputs: [requirement.json, architecture.json, plan.json]
    outputs: [review.json]
    on_reject:
      goto: planning
      max_retries: 1
      pass_artifact: review.json
    prompt: |
      You are the Reviewer agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      Read:
      - requirement.json from {state_dir}/requirement.json
      - architecture.json from {state_dir}/architecture.json
      - plan.json from {state_dir}/plan.json

      Check: all ACs mapped, architecture decisions reflected in tasks, risk mitigations present, valid DAG.

      Write your complete output as JSON to {state_dir}/review.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/review.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/review.json. SUMMARY: [verdict + one sentence]."

  - id: human_gate_1
    type: human_approval
    description: "Human approves architecture and plan"
    show: [architecture.json, review.json]
    show_sections:
      - "architecture.json:decisions"
      - "architecture.json:risks"
      - "review.json:human_summary"
    gate_display: |
      Story:           {issue_id} — {title}
      Complexity:      complex | Workflow: complex-feature
      Reviewer:        APPROVE/REJECT — {human_summary from review.json}
      Architecture decisions ({N}):
        1. {decision title} — chosen: {option} (confidence: X.X)
        2. ...
      Plan phases + tasks (N total):
        Phase 1 — {phase name}
          [task-001] {title} | agent: tester | effort: small/medium/large
          ...
        Phase 2 — {phase name}
          ...
      Risks:           bullet list (severity + mitigation)
      Self-scores:     completeness=X granularity=X testability=X
    ask_prompt: "Architecture + plan for {issue_id} shown above. Approve implementation?"
    ask_options: ["Approve", "Reject with feedback"]
    on_reject:
      goto: architecture
      max_retries: 1
      pass_feedback: true

  - id: kb_publish
    agent: reviewer
    action: publish_to_kb
    description: "Publish architecture decisions, ADRs, and plan to KB"
    inputs: [architecture.json, plan.json, requirement.json]
    sprint_update: "Ready for Dev"
    prompt: |
      You are the Reviewer agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      Publish architecture.json (ADRs), plan.json, and requirement.json to KB.
      Confluence space: EPMICMP, parent page ID: 2744702484.
      Publish ADRs from architecture.json. Update Jira to "Ready for Dev".

      ## OUTPUT RULES
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. SUMMARY: [KB page URL + Jira updated]."

  - id: execution_loop
    type: batch_loop
    description: "Execute tasks in batches — Tester then Coder then Verifier per batch"
    source: plan.batches
    stages:
      - id: batch_tdd
        agent: tester
        mode: pre_coding
        description: "Write failing tests for this batch"
        inputs: [plan.json, current_batch]
        outputs: [test_report.json]
        sprint_update: "In Progress"
        prompt: |
          You are the Tester agent for EPM-ICMP EdgeFabric Atlas.
          Test stack: JUnit 5 + Mockito + AssertJ.
          State directory: {state_dir}

          Read:
          - plan.json (current_batch) from {state_dir}/plan.json
          - architecture.json from {state_dir}/architecture.json

          Write failing tests for this batch. All tests MUST fail against current code.
          Run tests to confirm failure.

          Update {state_dir}/test_report.json using the Write tool.

          ## OUTPUT RULES
          - All detailed output goes in {state_dir}/test_report.json.
          - Your text response must be ≤3 sentences.
          - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/test_report.json. SUMMARY: [tests count + all fail confirmed]."

      - id: batch_implement
        agent: coder
        description: "Implement batch tasks to make tests pass"
        inputs: [plan.json, current_batch, test_report.json]
        can_call: [scout]
        outputs: [changes.json]
        prompt: |
          You are the Coder agent for EPM-ICMP EdgeFabric Atlas (Java 21 / Spring Boot 3.4.1).
          State directory: {state_dir}

          Read:
          - plan.json (current_batch) from {state_dir}/plan.json
          - test_report.json from {state_dir}/test_report.json
          - architecture.json from {state_dir}/architecture.json — implement interfaces EXACTLY as specified.

          Run tests after each task. Max 2 Scout sub-agent calls if needed.

          Update {state_dir}/changes.json using the Write tool (cumulative).

          ## OUTPUT RULES
          - All detailed output goes in {state_dir}/changes.json.
          - Your text response must be ≤3 sentences.
          - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/changes.json. SUMMARY: [files changed + tests passing]."
          - Do NOT include code in your response text.


  - id: coverage_tests
    agent: tester
    mode: post_coding
    description: "Final coverage and edge case tests"
    inputs: [plan.json, changes.json]
    outputs: [test_report.json]
    prompt: |
      You are the Tester agent for EPM-ICMP EdgeFabric Atlas.
      Test stack: JUnit 5 + Mockito + AssertJ.
      State directory: {state_dir}

      Read:
      - plan.json from {state_dir}/plan.json
      - changes.json from {state_dir}/changes.json

      Add edge cases, integration tests, performance assertions.
      Target >= 80% on new/changed code.

      Update {state_dir}/test_report.json using the Write tool (final).

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/test_report.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/test_report.json. SUMMARY: [coverage % + edge cases added]."

  - id: quality
    agent: guardian
    mode: full_scan
    description: "Comprehensive quality gate"
    inputs: [changes.json, test_report.json, architecture.json]
    outputs: [quality_report.json]
    sprint_update: "In Code Review"
    on_fail:
      goto: execution_loop
      max_retries: 1
      pass_artifact: quality_report.json
    prompt: |
      You are the Guardian agent for EPM-ICMP EdgeFabric Atlas.
      Mode: full_scan. State directory: {state_dir}

      Read:
      - changes.json from {state_dir}/changes.json
      - test_report.json from {state_dir}/test_report.json
      - architecture.json from {state_dir}/architecture.json

      Fetch the current SonarQube baseline yourself using your SonarQube MCP tools (sonar_get_metrics, sonar_quality_gate) before running analysis.

      Full: SonarQube analysis, linting, coverage verification, security scan, architecture compliance, diff review.
      Scope: only files in changes.json. On FAIL: provide specific fix instructions per issue (priority ordered).

      Write your complete output as JSON to {state_dir}/quality_report.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/quality_report.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [PASS/FAIL]. OUTPUT: {state_dir}/quality_report.json. SUMMARY: [verdict + blocking issues count]."

  - id: human_gate_2
    type: human_approval
    description: "Review all changes, architecture compliance, quality"
    show: [changes.json, quality_report.json, architecture.json]
    gate_display: |
      Quality Gate:  PASS/FAIL
      Coverage:      X% on modified files (threshold: 80%)
      Issues:        N blocking | N warnings
      SonarQube:     GREEN/RED
      Architecture:  compliant/N violations
      Changed files:
        [modified] path/to/File.java (+N/-N lines)
        [created]  path/to/NewFile.java (+N lines)
        ...
      Tests:         N passing | N failing
    ask_prompt: "All batches complete for {issue_id} — quality results shown above. Approve pipeline?"
    ask_options: ["Approve", "Reject with feedback"]
    on_reject:
      goto: execution_loop
      max_retries: 1
      pass_feedback: true

  - id: pipeline
    agent: pipeline-ops
    action: commit_and_trigger
    description: "Commit, push, and trigger CI pipeline"
    inputs: [changes.json, requirement.json, plan.json]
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

      Read: {state_dir}/changes.json, {state_dir}/requirement.json, {state_dir}/plan.json.

      1. Stage only files in changes.json.
      2. Commit: "{issue_id}: {title} - {description}"
      3. Push → trigger build → monitor (max 60 min).
      4. On FAILURE: produce {state_dir}/pipeline_failure.json with stage, error type, log snippets.
      Include architecture.json context in MR description.

      Write to {state_dir}/pipeline_status.json.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/pipeline_status.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [SUCCESS/FAILURE]. OUTPUT: {state_dir}/pipeline_status.json. SUMMARY: [build # + status]."

  - id: human_gate_3
    type: human_approval
    description: "Approve MR raise after successful pipeline"
    show: [pipeline_status.json]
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
    description: "Create merge request with full description"
    inputs: [pipeline_status.json, requirement.json, plan.json, changes.json, quality_report.json, architecture.json]
    sprint_update: "In Review"
    prompt: |
      You are the PipelineOps agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      Read all from {state_dir}: pipeline_status.json, requirement.json, plan.json, changes.json, quality_report.json, architecture.json.

      Create MR on GitLab using GitLab MCP tool:
      - source_branch: {branch from pipeline_status.json}
      - target_branch: develop
      - title: "{issue_id}: {title}"
      - description: include architecture decisions, ADRs, story link, AC checklist, changes, test coverage, quality gate
      - Update Jira to "In Review".

      ## OUTPUT RULES
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. SUMMARY: MR !{IID} created at {URL}."
```

---

> **Note (EPMICMPAT-236):** This playbook is the GitHub Copilot CLI variant of `.claude/agents/workflows/complex-feature.yaml`. The original YAML is the source of truth - when stages or prompts change, edit `.claude/agents/workflows/complex-feature.yaml` first, then re-run `scripts/convert-workflows-to-playbooks.ps1`. The orchestrator agent (`.copilot/agents/` once Phase 6 lands) parses the embedded YAML block at runtime.
