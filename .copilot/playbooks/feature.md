# Playbook: feature

> Standard feature or medium-bugfix path with full planning cycle

**Complexity:** `medium`
**Stages:** 13
**Agents involved:** analyst, coder, guardian, pipeline-ops, planner, reviewer, tester

## Stage IDs (execution order)

```
  requirements
  planning
  review_plan
  human_gate_1
  kb_publish
  tdd_tests
  implementation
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
name: feature
description: Standard feature or medium-bugfix path with full planning cycle
complexity: medium

triggers:
  - complexity: medium
  - pipeline_type: [feature, bugfix, refactor]

stages:
  - id: requirements
    agent: analyst
    description: "Full requirements gathering with interview"
    inputs: [user_input]
    outputs: [requirement.json]
    sprint_update: "In Analysis"
    config:
      max_interview_rounds: 3
    prompt: |
      You are the Analyst agent for EPM-ICMP EdgeFabric Atlas.
      Jira: https://jiraeu.epam.com, project: EPMICMPAT
      State directory: {state_dir}

      1. Fetch {issue_id} — title, description, full AC, subtasks, priority, story points.
      2. Transition to "In Analysis".
      3. Conduct gap interview — max 3 rounds, max 3 questions each. Skip if AC is complete.
      4. Classify as medium complexity.

      Write your complete output as JSON to {state_dir}/requirement.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/requirement.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/requirement.json. SUMMARY: [one sentence]."

  - id: planning
    agent: planner
    description: "Decompose into task DAG"
    inputs: [requirement.json]
    outputs: [plan.json]
    can_call: [scout]
    prompt: |
      You are the Planner agent for EPM-ICMP EdgeFabric Atlas.
      Dependency chain: hashing-core → consistent-hashing-core → load-balancer-service ↔ cache-node-service ↔ service-registry
      State directory: {state_dir}

      Read requirement.json from {state_dir}/requirement.json.

      1. Call Scout (sub-agent, max 3 calls) to verify file paths and module structure.
      2. Decompose into atomic tasks as a DAG — test tasks MUST precede their implementation tasks (TDD ordering).
      3. Assign each task to: tester (pre/post_coding) or coder.
      4. Estimate effort per task (small/medium/large).
      5. Self-score completeness/granularity/testability >= 0.7 before submitting.

      Write your complete output as JSON to {state_dir}/plan.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/plan.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/plan.json. SUMMARY: [one sentence]."

  - id: review_plan
    agent: reviewer
    description: "Validate plan against requirements"
    inputs: [requirement.json, plan.json]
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
      - plan.json from {state_dir}/plan.json

      Check: all ACs mapped to tasks, valid TDD ordering DAG, no task > 100 LOC, feasible paths.

      Write your complete output as JSON to {state_dir}/review.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/review.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/review.json. SUMMARY: [verdict + one sentence]."

  - id: human_gate_1
    type: human_approval
    description: "Human approves the execution plan"
    show: [review.json]
    show_section: "human_summary"
    gate_display: |
      Story:        {issue_id} — {title}
      Complexity:   medium | Workflow: feature
      Reviewer:     APPROVE/REJECT — {human_summary from review.json}
      Tasks (N):
        Phase 1 — {phase name}
          [task-001] {title} | agent: tester | effort: small/medium/large
          [task-002] {title} | agent: coder  | effort: small/medium/large
          ...
        Phase 2 — {phase name}
          ...
      Critical path: task-X → task-Y → task-Z (N min)
      Self-scores:   completeness=X granularity=X testability=X
      Risks:         bullet list from requirement.json
    ask_prompt: "Plan for {issue_id} shown above. Approve execution?"
    ask_options: ["Approve", "Reject with feedback"]
    on_reject:
      goto: requirements
      max_retries: 2
      pass_feedback: true

  - id: kb_publish
    agent: reviewer
    action: publish_to_kb
    description: "Publish approved plan to knowledge base"
    inputs: [plan.json, requirement.json]
    sprint_update: "Ready for Dev"
    prompt: |
      You are the Reviewer agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      Publish approved plan.json and requirement.json to KB.
      Confluence space: EPMICMP, parent page ID: 2744702484.
      Update Jira to "Ready for Dev".

      ## OUTPUT RULES
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. SUMMARY: [KB page published or error]."

  - id: tdd_tests
    agent: tester
    mode: pre_coding
    description: "Write failing TDD tests from acceptance criteria"
    inputs: [plan.json, requirement.json]
    outputs: [test_report.json]
    can_call: [scout]
    sprint_update: "In Progress"
    prompt: |
      You are the Tester agent for EPM-ICMP EdgeFabric Atlas.
      Test stack: JUnit 5 + Mockito + AssertJ.
      State directory: {state_dir}

      Read:
      - plan.json from {state_dir}/plan.json
      - requirement.json from {state_dir}/requirement.json

      For each task assigned to tester (mode: pre_coding):
      1. Call Scout (sub-agent, max 2 calls) to find existing test patterns.
      2. Write failing tests from AC. Each test MUST fail against current code.
      3. Run tests to confirm failure.

      Write your complete output as JSON to {state_dir}/test_report.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/test_report.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/test_report.json. SUMMARY: [tests written count + confirmation they fail]."

  - id: implementation
    agent: coder
    description: "Implement tasks to make tests pass"
    inputs: [plan.json, test_report.json]
    can_call: [scout]
    foreach: plan.batches
    outputs: [changes.json]
    prompt: |
      You are the Coder agent for EPM-ICMP EdgeFabric Atlas (Java 21 / Spring Boot 3.4.1).
      State directory: {state_dir}

      Read:
      - plan.json (current batch) from {state_dir}/plan.json
      - test_report.json from {state_dir}/test_report.json

      Atlas coding rules:
      - @Component/@Service/@Repository Spring patterns, SLF4J (@Slf4j), Lombok
      - LRU hot path: NEVER add locks. isInList() guard must be respected.
      - Do NOT modify test files. Do NOT add Maven deps without justification. YAGNI.

      For each coder task in this batch:
      1. Run failing tests to confirm they fail.
      2. Implement minimum code to make tests pass.
      3. Run tests after each significant change. Max 2 Scout sub-agent calls if needed.

      Write your complete output as JSON to {state_dir}/changes.json using the Write tool (cumulative).

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/changes.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/changes.json. SUMMARY: [files changed count + tests passing]."
      - Do NOT include code snippets in your response text.

  - id: coverage_tests
    agent: tester
    mode: post_coding
    description: "Add edge case and coverage tests"
    inputs: [plan.json, changes.json]
    outputs: [test_report.json]
    prompt: |
      You are the Tester agent for EPM-ICMP EdgeFabric Atlas.
      Test stack: JUnit 5 + Mockito + AssertJ.
      State directory: {state_dir}

      Read:
      - plan.json from {state_dir}/plan.json
      - changes.json from {state_dir}/changes.json

      1. Run coverage report on modified files.
      2. Add edge case tests, boundary condition tests, regression tests.
      3. Target >= 80% line and branch coverage on new/changed code.

      Update {state_dir}/test_report.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/test_report.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/test_report.json. SUMMARY: [coverage % + tests added count]."

  - id: quality
    agent: guardian
    mode: full_scan
    description: "Full quality gate — SonarQube, lint, security, review"
    inputs: [changes.json, test_report.json]
    outputs: [quality_report.json]
    sprint_update: "In Code Review"
    on_fail:
      goto: implementation
      max_retries: 2
      pass_artifact: quality_report.json
    prompt: |
      You are the Guardian agent for EPM-ICMP EdgeFabric Atlas.
      Mode: full_scan. State directory: {state_dir}

      Read:
      - changes.json from {state_dir}/changes.json
      - test_report.json from {state_dir}/test_report.json

      Fetch the current SonarQube baseline yourself using your SonarQube MCP tools (sonar_get_metrics, sonar_quality_gate) before running analysis.

      Run: SonarQube analysis, linting, coverage verification, security scan, code diff review.
      Scope: only files in changes.json. Do NOT report pre-existing issues in unmodified files.
      On FAIL: provide specific fix instructions per issue (priority ordered).

      Write your complete output as JSON to {state_dir}/quality_report.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/quality_report.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [PASS/FAIL]. OUTPUT: {state_dir}/quality_report.json. SUMMARY: [verdict + blocking issue count]."
      - Do NOT include code snippets or full issue lists in your response text.

  - id: human_gate_2
    type: human_approval
    description: "Review all changes and quality report"
    show: [changes.json, quality_report.json, test_report.json]
    gate_display: |
      Quality Gate:  PASS/FAIL
      Coverage:      X% on modified files (threshold: 80%)
      Issues:        N blocking | N warnings
      SonarQube:     GREEN/RED
      Changed files:
        [modified] path/to/File.java (+N/-N lines)
        [created]  path/to/NewFile.java (+N lines)
        ...
      Tests:         N passing | N failing
    ask_prompt: "Quality gate results for {issue_id} shown above. Approve pipeline trigger?"
    ask_options: ["Approve", "Reject with feedback"]
    on_reject:
      goto: implementation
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

      Read:
      - changes.json from {state_dir}/changes.json
      - requirement.json from {state_dir}/requirement.json
      - plan.json from {state_dir}/plan.json

      1. Stage only files in changes.json.
      2. Commit: "{issue_id}: {title} - {description}"
      3. Push → trigger build → monitor (max 60 min).
      4. On FAILURE: produce {state_dir}/pipeline_failure.json with stage, error type, log snippets.

      Write your complete output as JSON to {state_dir}/pipeline_status.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/pipeline_status.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [SUCCESS/FAILURE]. OUTPUT: {state_dir}/pipeline_status.json. SUMMARY: [build number + status]."
      - Do NOT include log snippets in your response text.

  - id: human_gate_3
    type: human_approval
    description: "Approve MR raise after successful pipeline"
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
    description: "Create merge request with full description"
    inputs: [pipeline_status.json, requirement.json, plan.json, changes.json, quality_report.json]
    sprint_update: "In Review"
    prompt: |
      You are the PipelineOps agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      Read all from {state_dir}: pipeline_status.json, requirement.json, plan.json, changes.json, quality_report.json.

      Create MR on GitLab using GitLab MCP tool:
      - source_branch: {branch from pipeline_status.json}
      - target_branch: develop
      - title: "{issue_id}: {title}"
      - description: include story link, AC checklist, files changed, test coverage, quality gate status
      - Update Jira to "In Review".

      ## OUTPUT RULES
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. SUMMARY: MR !{IID} created at {URL}."
```

---

> **Note (EPMICMPAT-236):** This playbook is the GitHub Copilot CLI variant of `.claude/agents/workflows/feature.yaml`. The original YAML is the source of truth - when stages or prompts change, edit `.claude/agents/workflows/feature.yaml` first, then re-run `scripts/convert-workflows-to-playbooks.ps1`. The orchestrator agent (`.copilot/agents/` once Phase 6 lands) parses the embedded YAML block at runtime.
