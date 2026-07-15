---
name: jenkins-branch-status
description: "Fetch Jenkins pipeline status for an Atlas branch, handling slash-encoding automatically. Use for any pipeline status check or build diagnosis. Accepts branch_name as input."
---

## Input
- `branch_name`: The Git branch name (e.g., `develop`, `feature/EPMICMPAT-42-lru-eviction`)

## Constants
- **Jenkins job path:** `job/EPM-ICMP/job/EPM-ICMP-JAN2026/job/EPM-ICMP-EDGEFABRIC/job/EPM-ICMP-EFATLAS/job/EPM-ICMP-ci-test`

## Steps

1. **Encode branch name for Jenkins:**
   - If the branch contains `/`, replace each `/` with `%252F` (double URL encoding).
   - Examples:
     - `develop` → `develop`
     - `feature/EPMICMPAT-42-lru-eviction` → `feature%252FEPMICMPAT-42-lru-eviction`
     - `testing/integration-testing-CN-SR` → `testing%252Fintegration-testing-CN-SR`
     - `hotfix/EPMICMPAT-99-fix` → `hotfix%252FEPMICMPAT-99-fix`

2. **Fetch branch status:**
   Call `jenkins_get_branch_status` with the encoded branch name to get the latest build info.

3. **If last build is SUCCESS:**
   Return the success summary and stop.

4. **If last build FAILED or UNSTABLE:**
   a. Call `jenkins_get_build_info` with the failed build number to identify the failed stage and duration.
   b. Call `jenkins_get_console_log` with the failed build number.
   c. Extract only lines containing `ERROR`, `FAILURE`, `EXCEPTION`, or `FATAL` (max 20 lines).
   d. Classify the failure type:
      - `COMPILE_ERROR`: javac errors, symbol not found, cannot resolve
      - `TEST_FAILURE`: test failures, assertion errors, expected/actual mismatch
      - `DEPENDENCY_ERROR`: dependency resolution, artifact not found, POM errors
      - `CONFIG_ERROR`: Spring context, bean creation, property binding
      - `INFRA_ERROR`: Docker, network, timeout, OOM, disk
      - `QUALITY_GATE_FAILURE`: SonarQube gate, quality threshold

5. **Determine suggested action:**
   - `COMPILE_ERROR` / `TEST_FAILURE` / `CONFIG_ERROR` → Delegate to `/code` for source fix
   - `DEPENDENCY_ERROR` → Check `pom.xml` or Maven repo availability
   - `INFRA_ERROR` → Check Jenkins agent health or Docker daemon
   - `QUALITY_GATE_FAILURE` → Delegate to `/quality` for SonarQube issue triage

## Output

```
Branch: {branch_name}
Encoded: {encoded_branch_name}
Build: #{number}
Status: ✅ SUCCESS | ❌ FAILURE | ⚠️ UNSTABLE | 🔄 RUNNING | ⏸️ QUEUED
Duration: {time}
Stage: {last completed or failed stage}

[If failed/unstable:]
Failed Stage: {stage_name}
Failure Type: {classification}

Errors (top 20):
  1. {error line}
  2. {error line}
  ...

Suggested Action: {fix recommendation or agent delegation}
```

---

> **Note (EPMICMPAT-236):** This file is the GitHub Copilot CLI variant of `.claude/skills/jenkins-branch-status/SKILL.md`. The original Claude Code skill file is the source of truth - when steps change, edit `.claude/skills/jenkins-branch-status/SKILL.md` first, then re-run `scripts/convert-skills-to-copilot.ps1`. Frontmatter fields `type`, `invoked_by`, `human_command` are dropped (Copilot CLI ignores them); MCP tool naming is normalized.
