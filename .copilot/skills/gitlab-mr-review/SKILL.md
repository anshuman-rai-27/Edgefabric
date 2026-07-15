---
name: gitlab-mr-review
description: "Fetch a GitLab Merge Request and produce a structured review: diff summary, changed modules, risk level, and checklist. Use during MR review, quality verification, or before merging."
---

## Input
- `mr_id`: The GitLab MR number (e.g., `75`)
- `target_branch` (optional): Expected target branch to validate (e.g., `develop`). If omitted, skip target check.

## Constants
- **GitLab project:** `epm-icmp/jan2026/edgefabric/atlas/edgefabric`
- **GitLab URL:** `https://githyd.epam.com`

## Steps

1. **Fetch MR details:**
   Call `gitlab_get_mr` with the provided `mr_id`.
   Extract: title, source branch, target branch, author, state, created/updated timestamps, description.

2. **Validate target branch (if provided):**
   If `target_branch` is set and does not match the MR's target branch, flag a warning.

3. **Fetch changed files:**
   Call `gitlab_get_mr_changes` with `mr_id`.
   Group changed files by Atlas module:
   - `hashing-core/` → HASHING-CORE
   - `consistent-hashing-core/` → CONSISTENT-HASHING
   - `load-balancer-service/` → LOAD-BALANCER
   - `cache-node-service/` → CACHE-NODE
   - `service-registry/` → SERVICE-REGISTRY
   - Root files (`pom.xml`, `docker-compose.yml`, etc.) → INFRA

4. **Assess risk level:**
   - 🔴 HIGH — changes in `hashing-core` or `consistent-hashing-core` (downstream impact), or >20 files changed
   - 🟠 MEDIUM — changes span 3+ modules, or critical files touched (`SwimProtocol`, `QuorumManager`, `ConsistentHashRing`)
   - 🟢 LOW — changes in single module, tests only, or config/docs only

5. **Generate review checklist:**
   - [ ] Title matches naming convention `EPMICMPAT-{N}: {title}`
   - [ ] Source branch matches `feature/EPMICMPAT-{N}-*` or `hotfix/*`
   - [ ] Target branch is correct (`develop` for features, `main`/`master` for hotfixes)
   - [ ] Description is present
   - [ ] Test files included alongside source changes
   - [ ] No `pom.xml` version bumps in feature branches
   - [ ] No secrets or tokens in diff

## Output

```
MR !{mr_id}: {title}
Author:  {author}
State:   {OPEN | MERGED | CLOSED}
{source_branch} → {target_branch} {⚠️ WRONG TARGET if mismatch}
Created: {date}  Updated: {date}

Risk Level: 🔴 HIGH | 🟠 MEDIUM | 🟢 LOW
Reason: {risk reason}

Changed Modules ({total files} files):
  CACHE-NODE        {N} files
  LOAD-BALANCER     {N} files
  SERVICE-REGISTRY  {N} files
  INFRA             {N} files

Review Checklist:
  ✅ Title convention
  ✅ Branch convention
  ❌ No test files found for changed sources
  ✅ No secrets detected
  ...

Verdict: ✅ LOOKS GOOD | ⚠️ NEEDS ATTENTION | ❌ BLOCK MERGE
```

---

> **Note (EPMICMPAT-236):** This file is the GitHub Copilot CLI variant of `.claude/skills/gitlab-mr-review/SKILL.md`. The original Claude Code skill file is the source of truth - when steps change, edit `.claude/skills/gitlab-mr-review/SKILL.md` first, then re-run `scripts/convert-skills-to-copilot.ps1`. Frontmatter fields `type`, `invoked_by`, `human_command` are dropped (Copilot CLI ignores them); MCP tool naming is normalized.
