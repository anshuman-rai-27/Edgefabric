---
name: sonarqube-gate-summary
description: "Check SonarQube quality gate and triage issues for the Atlas project. Use for any quality verification step — post-build, MR review, health check, or quality debt analysis. Accepts optional branch_name as input."
---

## Input
- `branch_name` (optional): Specific branch to check. If omitted, checks the default branch.

## Constants
- **SonarQube project key:** `EPM-ICMP-ATLAS`
- **SonarQube URL:** `https://sonarhyd.epam.com`

## Steps

1. **Quality gate status:**
   Call `sonar_quality_gate` with projectKey `EPM-ICMP-ATLAS` (and branch if provided).

2. **Fetch issues:**
   Call `sonar_get_issues` with projectKey `EPM-ICMP-ATLAS`, severities `BLOCKER,CRITICAL,MAJOR`.
   If a branch is specified, include it in the query.

3. **Fetch security hotspots:**
   Call `sonar_get_hotspots` with projectKey `EPM-ICMP-ATLAS`.

4. **Fetch metrics:**
   Call `sonar_get_metrics` with projectKey `EPM-ICMP-ATLAS` for these metric keys:
   `coverage`, `duplicated_lines_density`, `reliability_rating`, `security_rating`, `sqale_rating`, `ncloc`

5. **Triage issues into categories:**
   - 🔴 **MUST-FIX (blocks merge):** All Bugs, all Vulnerabilities, all Security Hotspots — regardless of severity
   - 🟠 **SHOULD-FIX:** MAJOR Code Smells
   - 🔵 **NICE-TO-FIX (do not block):** MINOR/INFO Code Smells, Duplication

6. **Compute quality score (1–10):**
   - Start at 10
   - −3 per BLOCKER bug or vulnerability
   - −2 per CRITICAL bug or vulnerability
   - −1 per security hotspot
   - −1 if coverage < 80%
   - −0.5 per MAJOR code smell (cap deduction at −2)
   - Floor at 1

7. **Determine verdict:**
   - `MERGE OK` — gate PASS, zero MUST-FIX issues
   - `FIX REQUIRED` — gate FAIL or any MUST-FIX bugs/vulnerabilities present
   - `SECURITY BLOCK` — any security hotspot or vulnerability with severity BLOCKER/CRITICAL

## Output

```
Quality Gate: ✅ PASS | ❌ FAIL
Branch: {branch or "default"}
Quality Score: {X}/10

Metrics:
  Coverage:        {X}%
  Duplication:     {X}%
  Reliability:     {rating letter}
  Security:        {rating letter}
  Maintainability: {rating letter}
  Lines of Code:   {N}

Issues Summary:
  🔴 Bugs:            {count}
  🔴 Vulnerabilities:  {count}
  🔒 Security Hotspots: {count}
  🟠 Major Smells:     {count}
  🔵 Minor/Info Smells: {count}

[If MUST-FIX issues exist:]
Must-Fix List:
  1. [{type}] {file}:{line} — {message} (severity: {severity})
  2. ...

Verdict: MERGE OK ✅ | FIX REQUIRED ❌ | SECURITY BLOCK 🔴
```

---

> **Note (EPMICMPAT-236):** This file is the GitHub Copilot CLI variant of `.claude/skills/sonarqube-gate-summary/SKILL.md`. The original Claude Code skill file is the source of truth - when steps change, edit `.claude/skills/sonarqube-gate-summary/SKILL.md` first, then re-run `scripts/convert-skills-to-copilot.ps1`. Frontmatter fields `type`, `invoked_by`, `human_command` are dropped (Copilot CLI ignores them); MCP tool naming is normalized.
