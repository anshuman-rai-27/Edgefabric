# Playbook: release

> Release validation — VM checks, load tests, E2E, reporting

**Complexity:** `n/a`
**Stages:** 8
**Agents involved:** analyst, pipeline-ops, release-pilot, reviewer

## Stage IDs (execution order)

```
  requirements
  human_gate_1
  release_validation
  human_gate_2
  kb_publish
  production_deploy
  post_deploy_verify
  close_release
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
name: release
description: Release validation — VM checks, load tests, E2E, reporting
complexity: n/a

triggers:
  - pipeline_type: release
  - branch_pattern: "release/*"
  - explicit_command: "/plan release"

prerequisites:
  - "All feature work merged to release branch"
  - "Release ticket exists in Jira"

stages:
  - id: requirements
    agent: analyst
    description: "Gather release scope from ticket and merged changes"
    inputs: [user_input]
    outputs: [requirement.json]
    sprint_update: "In Analysis"
    prompt: |
      You are the Analyst agent for EPM-ICMP EdgeFabric Atlas.
      Jira: https://jiraeu.epam.com, project: EPMICMPAT
      State directory: {state_dir}

      RELEASE MODE.
      1. Fetch release ticket. Gather scope from all merged stories since last release.
      2. Transition to "In Analysis".
      3. Compile: stories included, affected modules, breaking changes, migration notes.

      Write your complete output as JSON to {state_dir}/requirement.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/requirement.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/requirement.json. SUMMARY: [stories count + modules affected]."

  - id: human_gate_1
    type: human_approval
    description: "Confirm release scope before validation"
    show: [requirement.json]
    gate_display: |
      Release:     {version} — {title}
      Scope:       bullet list of included stories/modules
      Modules:     list modules_affected
      Constraints: bullet list of constraints
    ask_prompt: "Release scope for {issue_id} shown above. Begin validation?"
    ask_options: ["Begin", "Cancel"]

  - id: release_validation
    agent: release-pilot
    description: "Full release validation — VM check, load test, E2E"
    inputs: [requirement.json]
    outputs: [release_report.json]
    sprint_update: "In Testing"
    on_fail:
      escalate: human
      show: [release_report.json]
      message: "Release validation failed. Review report for details."
    prompt: |
      You are the ReleasePilot agent for EPM-ICMP EdgeFabric Atlas.
      Azure resource group: epm-icmp
      Jenkins: job/EPM-ICMP/job/EPM-ICMP-JAN2026/job/EPM-ICMP-EDGEFABRIC/job/EPM-ICMP-EFATLAS/job/EPM-ICMP-ci-test
      Confluence: https://kb.epam.com, space: EPMICMP, parent: 2744702484
      State directory: {state_dir}

      Read requirement.json from {state_dir}/requirement.json.
      parallel_tests: true (load tests and E2E can run simultaneously on separate VMs)

      1. VM Health Check FIRST — verify ServiceRegistryVM, LoadBalancerVM, CacheNodeVM are running,
         CPU < 80%, memory < 70%, disk < 85%. ABORT if unhealthy.
      2. Trigger load test pipeline. Monitor. Validate: P95 < 100ms, error_rate < 0.1%, throughput >= 2000 rps.
      3. Trigger E2E test pipeline. Monitor. All critical paths must pass.
      4. Compare with prior release — flag any regression > 10%.
      5. Draft release notes from requirement.json scope.
      6. Update release ticket with progress comments.

      On FAILURE: escalate to human immediately with release_report.json.

      Write your complete output as JSON to {state_dir}/release_report.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/release_report.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [RELEASE_READY/RELEASE_BLOCKED]. OUTPUT: {state_dir}/release_report.json. SUMMARY: [verdict + key metrics]."

  - id: human_gate_2
    type: human_approval
    description: "Human reviews release validation report"
    show: [release_report.json]
    show_sections:
      - "verdict"
      - "load_test.results"
      - "e2e_tests"
      - "release_notes_draft"
    gate_display: |
      Release:       {version}
      VM Health:     ServiceRegistryVM ✓ | LoadBalancerVM ✓ | CacheNodeVM ✓
      Load Test:     P95={X}ms | error_rate={X}% | throughput={X}rps
      E2E Tests:     N passed | N failed
      Regressions:   none / list if >10%
      Verdict:       RELEASE_READY / RELEASE_BLOCKED
    ask_prompt: "Release validation for {issue_id} shown above. Approve production deployment?"
    ask_options: ["Approve deployment", "Cancel"]

  - id: kb_publish
    agent: reviewer
    action: publish_to_kb
    description: "Publish release report and notes to KB"
    inputs: [release_report.json]
    prompt: |
      You are the Reviewer agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      Publish release_report.json and release notes to KB.
      Confluence space: EPMICMP, parent: 2744702484.
      Publish as: release_notes. Tag with version and date.

      ## OUTPUT RULES
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. SUMMARY: [KB page URL]."

  - id: production_deploy
    agent: pipeline-ops
    action: trigger_production
    description: "Trigger production deployment pipeline"
    inputs: [release_report.json, requirement.json]
    outputs: [pipeline_status.json]
    monitor: true
    sprint_update: "Deploying"
    on_fail:
      escalate: human
      message: "Production deployment failed. Immediate attention required."
    prompt: |
      You are the PipelineOps agent for EPM-ICMP EdgeFabric Atlas.
      Jenkins: job/EPM-ICMP/job/EPM-ICMP-JAN2026/job/EPM-ICMP-EDGEFABRIC/job/EPM-ICMP-EFATLAS/job/EPM-ICMP-ci-test
      GitLab: epm-icmp/jan2026/edgefabric/atlas/edgefabric
      State directory: {state_dir}

      Read: {state_dir}/release_report.json, {state_dir}/requirement.json.

      PRODUCTION DEPLOYMENT. pipeline_type: production. require_approval_tag: true.
      Trigger production pipeline on release branch. Monitor until complete.
      On FAILURE: escalate to human immediately.
      Update Jira to "Deploying".

      Write to {state_dir}/pipeline_status.json.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/pipeline_status.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [SUCCESS/FAILURE]. OUTPUT: {state_dir}/pipeline_status.json. SUMMARY: [deploy status]."

  - id: post_deploy_verify
    agent: release-pilot
    action: post_deploy_check
    description: "Post-deployment health verification"
    inputs: [pipeline_status.json]
    outputs: [release_report.json]
    prompt: |
      You are the ReleasePilot agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      Read pipeline_status.json from {state_dir}/pipeline_status.json.

      POST-DEPLOYMENT HEALTH CHECK. Wait 60 seconds after deploy.
      Verify all 3 VMs running expected new image tags.
      Smoke check: GET /registry/nodes (expect >= 3 nodes).

      Update {state_dir}/release_report.json with post_deploy_status.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/release_report.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [HEALTHY/UNHEALTHY]. OUTPUT: {state_dir}/release_report.json. SUMMARY: [VMs healthy + nodes count]."

  - id: close_release
    agent: pipeline-ops
    action: close_release
    description: "Update tickets, tag release, close sprint items"
    inputs: [release_report.json, requirement.json]
    sprint_update: "Done"
    prompt: |
      You are the PipelineOps agent for EPM-ICMP EdgeFabric Atlas.
      GitLab: epm-icmp/jan2026/edgefabric/atlas/edgefabric
      State directory: {state_dir}

      Read: {state_dir}/release_report.json, {state_dir}/requirement.json.

      1. Tag release in GitLab (e.g., v{version}).
      2. Update all included Jira tickets to Done.
      3. Close sprint items related to the release.
      4. Post final deployment confirmation comment on release ticket.

      ## OUTPUT RULES
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. SUMMARY: [tag URL + tickets closed count]."
```

---

> **Note (EPMICMPAT-236):** This playbook is the GitHub Copilot CLI variant of `.claude/agents/workflows/release.yaml`. The original YAML is the source of truth - when stages or prompts change, edit `.claude/agents/workflows/release.yaml` first, then re-run `scripts/convert-workflows-to-playbooks.ps1`. The orchestrator agent (`.copilot/agents/` once Phase 6 lands) parses the embedded YAML block at runtime.
