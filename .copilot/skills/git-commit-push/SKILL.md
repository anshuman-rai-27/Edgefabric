---
name: git-commit-push
description: "Handles full git staging, commit message generation, secrets check, and push for a feature branch. Stages only the files listed in input — never uses wildcard staging. Enforces Atlas commit message format and branch naming conventions."
---

## Input

- `files`: List of file paths to stage (from `changes.json` — only these files, never others)
- `issue_id`: Jira issue key (e.g., `EPMICMPAT-225`)
- `title`: Story title for commit message
- `description`: One-line summary of what was implemented
- `branch`: Feature branch name (e.g., `feature/EPMICMPAT-225-delete-cache-endpoint`)

## Constants

- **Branch naming convention:** `feature/EPMICMPAT-{N}-{2-4-word-kebab-slug}`
- **Commit message format:** `{issue_id}: {title} - {description}`
- **Max commit summary length:** 72 characters
- **Forbidden operations:** `git add .`, `git add -A`, `git push --force`

## Steps

1. **Verify or create branch:**
   Run `git branch --list {branch}`.
   - If not found: `git checkout -b {branch}`
   - If found and not current: `git checkout {branch}`
   - If already current: confirm with `git branch --show-current`

2. **Stage only listed files:**
   For each path in `files`, run `git add "{path}"` individually.
   **NEVER** run `git add .` or `git add -A` — only stage the explicit list.

3. **Pre-commit secrets check:**
   Run `git diff --cached` and scan the output for these patterns:
   - Passwords: `password\s*=\s*["'][^"']{3,}["']`
   - API keys: `api[_-]?key\s*=\s*["'][^"']{10,}["']`
   - Tokens: `(token|secret)\s*=\s*["'][^"']{10,}["']`
   - AWS credentials: `AKIA[0-9A-Z]{16}`
   - Private keys: `-----BEGIN.*PRIVATE KEY-----`

   If any pattern matched → **ABORT**, report file and line, do not commit.

4. **Build commit message:**
   Format: `{issue_id}: {title} - {description}`
   If over 72 characters, truncate `description` with `…` at the 72-char boundary.
   Full untruncated description goes in the commit body (second paragraph).

5. **Commit:**
   Run `git commit -m "{message}"`.
   Verify exit code 0. If pre-commit hooks fail, report the hook output and stop.

6. **Push:**
   Run `git push -u origin {branch}`.
   **NEVER** use `--force` or `--force-with-lease`.
   If push is rejected (non-fast-forward), report and stop — do not rebase automatically.

## Output

```
Branch:  {branch}
Commit:  {short_sha}
Message: "{commit_message}"

Files staged ({count}):
  {file1}
  {file2}
  ...

Secrets check: CLEAR | ⚠️ BLOCKED — {pattern} found in {file}:{line}
Push: SUCCESS → origin/{branch} | FAILED — {error}
```

---

> **Note (EPMICMPAT-236):** This file is the GitHub Copilot CLI variant of `.claude/skills/git-commit-push/SKILL.md`. The original Claude Code skill file is the source of truth - when steps change, edit `.claude/skills/git-commit-push/SKILL.md` first, then re-run `scripts/convert-skills-to-copilot.ps1`. Frontmatter fields `type`, `invoked_by`, `human_command` are dropped (Copilot CLI ignores them); MCP tool naming is normalized.
