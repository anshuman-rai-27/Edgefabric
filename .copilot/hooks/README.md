# Atlas Git Hooks (Copilot CLI variant)

Cross-tool safety checks that run at **commit time**, not tool-use time. This means:
- They protect the repo regardless of which AI assistant (Claude Code, GitHub Copilot CLI) or human developer is committing.
- They live in version control (`.copilot/hooks/git/`) and apply uniformly to everyone after a one-time install.

## Active Hooks

| Hook | Type | Behavior | Source |
|---|---|---|---|
| `secret-scan.ps1` | pre-commit | Blocks commit if staged files contain hardcoded passwords, tokens, private keys, internal IPs, or localhost URLs. Skips `*/test/*` and `*.md`. | `.claude/hooks/pre-tool-use/no-secrets-in-code.ps1` |
| `protect-core-libs.ps1` | pre-commit | Warns when committing changes to `hashing-core/` or `consistent-hashing-core/` (shared library modules). Asks for `CONFIRM` in interactive shells; warns and allows in non-interactive (CI/agent) shells. | `.claude/hooks/pre-tool-use/protect-core-libs.ps1` |

## Dropped Hooks (intentionally not migrated)

| Old Hook | Why Dropped |
|---|---|
| `post-tool-use/log-file-changes.ps1` | Copilot CLI's `session_files` table tracks edits across sessions automatically. |
| `stop/log-token-usage.ps1` | Copilot CLI exposes `/usage` and a `token-usage` skill for the same data. |
| `post-tool-use/remind-to-update-agents-md.ps1` | Hard-coded an absolute Windows path (`C:\Users\JakkaAbhilashReddy\...`) and tracked changes via a hook-managed log file. The reminder is now part of the agent workflow itself. |

## Install (one-time per clone)

```powershell
pwsh .copilot/hooks/install.ps1
```

This sets `core.hooksPath = .copilot/hooks/git`. Every subsequent `git commit` runs the pre-commit hook chain.

## Bypass (only in emergencies)

```bash
git commit --no-verify
```

## Uninstall

```bash
git config --unset core.hooksPath
```

> **Note (EPMICMPAT-236):** Phase 7 of the `.claude/` -> `.copilot/` migration. The original Claude Code tool-use hooks in `.claude/hooks/` remain untouched and continue to work for Claude Code sessions. These git hooks are an additive cross-tool safety net.
