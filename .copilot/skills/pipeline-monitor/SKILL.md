---
name: pipeline-monitor
description: "CronCreate-based Jenkins build monitoring. Polls every 4 minutes (max 60 min / 15 checks), writes live updates to pipeline_status.json, and produces pipeline_failure.json on failure. 8x more token-efficient than inline polling (~3k tokens vs ~24k for a 60-min build)."
---

## Input

- `branch`: Feature branch name — will be Jenkins-encoded automatically
- `build_number`: Jenkins build number returned by `jenkins_trigger_build`
- `state_dir`: Directory path for writing `pipeline_status.json` and `pipeline_failure.json`
- `poll_interval_minutes` (optional): Default `4`
- `timeout_minutes` (optional): Default `60`

## Constants

- **Jenkins job:** `job/EPM-ICMP/job/EPM-ICMP-JAN2026/job/EPM-ICMP-EDGEFABRIC/job/EPM-ICMP-EFATLAS/job/EPM-ICMP-ci-test`
- **Branch encoding:** Replace each `/` with `%252F` (double URL encoding)
- **Max checks:** `floor(timeout_minutes / poll_interval_minutes)` = 15 by default
- **Token budget:** ~200 tokens/check × 15 checks = ~3k tokens maximum

## Steps

1. **Encode branch name:**
   Replace each `/` in branch with `%252F`.
   Example: `feature/EPMICMPAT-225-foo` → `feature%252FEPMICMPAT-225-foo`

2. **Write initial pipeline_status.json:**
   ```json
   {
     "branch": "{branch}",
     "encoded_branch": "{encoded_branch}",
     "build_number": {build_number},
     "status": "RUNNING",
     "triggered_at": "{iso_timestamp}",
     "poll_count": 0,
     "stages": []
   }
   ```

3. **Schedule CronCreate monitoring:**
   Signal the orchestrator to create a CronCreate job firing every `{poll_interval_minutes}` minutes.
   Each firing executes steps 4–6 below.

   > **Why CronCreate over inline polling:** Inline polling at 30s intervals costs ~24k tokens for a 60-min build. CronCreate at 4-min intervals costs ~3k tokens — 8× cheaper, non-blocking, no context accumulation.

4. **On each cron fire — fetch build status:**
   Call `jenkins_get_build_info` with encoded branch and `build_number`.
   Increment `poll_count`. Update `pipeline_status.json`:
   - Current `status` (RUNNING / SUCCESS / FAILURE / ABORTED)
   - Current stage name and status if stages are available

5. **Check terminal state:**

   | Condition | Action |
   |-----------|--------|
   | `status == SUCCESS` | Signal `CronDelete`. Proceed to step 7 (success path). |
   | `status == FAILURE` or `ABORTED` | Signal `CronDelete`. Proceed to step 6 (failure path). |
   | `poll_count >= max_checks` | Signal `CronDelete`. Set status `TIMEOUT`, escalate to human. |
   | Otherwise | Wait for next cron fire. |

6. **On FAILURE — produce failure analysis:**
   a. Call `jenkins_get_console_log` for `build_number`.
   b. Extract lines containing `ERROR`, `FAILURE`, `EXCEPTION`, or `FATAL` (max 20 lines).
   c. Classify failure type:

   | Type | Log signals |
   |------|-------------|
   | `COMPILE_ERROR` | `javac`, `symbol not found`, `cannot resolve`, `error: ` |
   | `TEST_FAILURE` | `Tests run:`, `FAILED`, `AssertionError`, `expected:` |
   | `DEPENDENCY_ERROR` | `artifact not found`, `POM`, `dependency resolution` |
   | `CONFIG_ERROR` | `BeanCreationException`, `ApplicationContext`, `property binding` |
   | `INFRA_ERROR` | `Docker`, `OOMKilled`, `Connection refused`, `timeout` |
   | `QUALITY_GATE_FAILURE` | `Quality gate`, `SonarQube`, `gate status: FAILED` |

   d. Determine suggested action:
   - `COMPILE_ERROR` / `TEST_FAILURE` / `CONFIG_ERROR` → Delegate to `/code`
   - `DEPENDENCY_ERROR` → Check `pom.xml` or Maven repository
   - `INFRA_ERROR` → Check Jenkins agent health or Docker daemon
   - `QUALITY_GATE_FAILURE` → Delegate to `/quality`

   e. Write `{state_dir}/pipeline_failure.json`.

7. **Write final pipeline_status.json** with terminal state, `completed_at`, `duration_seconds`, and `tokens_for_monitoring` estimate.

## Output — SUCCESS (`pipeline_status.json`)

```json
{
  "branch": "{branch}",
  "build_number": {N},
  "status": "SUCCESS",
  "triggered_at": "...",
  "completed_at": "...",
  "duration_seconds": {N},
  "poll_count": {N},
  "tokens_for_monitoring": {poll_count * 200},
  "stages": [
    {"name": "Build", "status": "SUCCESS"},
    {"name": "Unit Tests", "status": "SUCCESS"},
    {"name": "SonarQube", "status": "SUCCESS"}
  ]
}
```

## Output — FAILURE (`pipeline_failure.json`)

```json
{
  "build_number": {N},
  "failed_stage": "{stage_name}",
  "failure_type": "TEST_FAILURE | COMPILE_ERROR | DEPENDENCY_ERROR | CONFIG_ERROR | INFRA_ERROR | QUALITY_GATE_FAILURE",
  "error_lines": [
    "{error line 1}",
    "{error line 2}"
  ],
  "suggested_action": "Delegate to /code | Check pom.xml | Check Jenkins agent | Delegate to /quality"
}
```

---

> **Note (EPMICMPAT-236):** This file is the GitHub Copilot CLI variant of `.claude/skills/pipeline-monitor/SKILL.md`. The original Claude Code skill file is the source of truth - when steps change, edit `.claude/skills/pipeline-monitor/SKILL.md` first, then re-run `scripts/convert-skills-to-copilot.ps1`. Frontmatter fields `type`, `invoked_by`, `human_command` are dropped (Copilot CLI ignores them); MCP tool naming is normalized.
