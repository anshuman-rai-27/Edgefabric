---
name: maven-test-runner
description: "Runs Maven tests for Atlas modules (Java 21 / Spring Boot 3.4.1) and returns structured pass/fail and coverage results. Used by tester for TDD pre/post-coding verification and by coder to confirm tests pass after implementation."
---

## Input

- `module`: Atlas module to test — `load-balancer-service`, `cache-node-service`, `hashing-core`, `consistent-hashing-core`, `service-registry`, or `all`
- `test_class` (optional): Run a single test class (e.g., `CacheNodeControllerTest`). If omitted, runs all tests in the module.
- `mode`: `unit` (default) | `integration` | `all`

## Constants

- **Java version:** 21
- **Framework:** Spring Boot 3.4.1 + JUnit 5 + Mockito + AssertJ
- **Coverage threshold:** 80% line and branch coverage on modified files
- **Test timeout:** 5 minutes maximum

## Module → Directory Mapping

| Module | Directory |
|--------|-----------|
| `hashing-core` | `hashing-core/` |
| `consistent-hashing-core` | `consistent-hashing-core/` |
| `load-balancer-service` | `load-balancer-service/` |
| `cache-node-service` | `cache-node-service/` |
| `service-registry` | `service-registry/` |
| `all` | project root |

## Steps

1. **Build Maven command:**
   - Single module, all tests: `mvn test -pl {module}`
   - Single module, single class: `mvn test -pl {module} -Dtest={test_class}`
   - Integration tests: `mvn verify -pl {module}`
   - All modules: `mvn test` (from project root)
   - All with coverage: append `-Pcoverage` if JaCoCo profile exists

2. **Run tests:**
   Execute the Maven command via Bash. Capture stdout and stderr. Enforce 5-minute timeout.

3. **Parse Surefire results:**
   Extract from Maven output:
   - `Tests run: X, Failures: Y, Errors: Z, Skipped: W` — overall and per class
   - Individual failure messages: test name, assertion message, expected vs actual
   - Stack trace first line for `ERROR` cases

4. **Classify TDD status:**

   | Status | Condition | Meaning |
   |--------|-----------|---------|
   | `ALL_FAILED` | Failures+Errors == Total, Passed == 0 | ✅ Expected pre-coding (TDD) |
   | `ALL_PASSED` | Failures == 0, Errors == 0 | ✅ Expected post-coding |
   | `PARTIAL` | Some pass, some fail | ⚠️ Investigate — unexpected state |
   | `COMPILE_ERROR` | Build failed before tests ran | ❌ Fix compilation first |

5. **Extract coverage (if JaCoCo present):**
   Check for `target/site/jacoco/jacoco.xml` or Surefire XML.
   Parse per-file: line coverage % and branch coverage %.
   Report overall module coverage and whether 80% threshold is met.

## Output

```
Module:  {module}
Mode:    {mode}
Command: {mvn command}

Results:
  Total:   {N}
  Passed:  {N}
  Failed:  {N}
  Errors:  {N}
  Duration: {X}s

TDD Status: ALL_FAILED ✅ | ALL_PASSED ✅ | PARTIAL ⚠️ | COMPILE_ERROR ❌

[If failures exist:]
Failures:
  1. {test_class}#{test_name} → {assertion message}
  2. {test_class}#{test_name} → {error type}: {message}

[If coverage available:]
Coverage:
  {ClassName}.java: {line}% line, {branch}% branch
  Overall {module}: {X}%
  Threshold (80%): MET ✅ | NOT MET ❌ — need {delta}% more
```

---

> **Note (EPMICMPAT-236):** This file is the GitHub Copilot CLI variant of `.claude/skills/maven-test-runner/SKILL.md`. The original Claude Code skill file is the source of truth - when steps change, edit `.claude/skills/maven-test-runner/SKILL.md` first, then re-run `scripts/convert-skills-to-copilot.ps1`. Frontmatter fields `type`, `invoked_by`, `human_command` are dropped (Copilot CLI ignores them); MCP tool naming is normalized.
