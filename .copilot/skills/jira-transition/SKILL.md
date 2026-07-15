---
name: jira-transition
description: "Centralized Jira status transitions and comment posting. Resolves transition IDs by human-readable name, handles status name aliases, and optionally posts a comment alongside the transition. Replaces duplicated inline transition logic across analyst, pipeline-ops, and reviewer."
---

## Input

- `issue_key`: Jira issue key (e.g., `EPMICMPAT-225`)
- `target_status`: Human-readable status name (e.g., `"In Analysis"`, `"In Progress"`, `"In Review"`, `"Done"`)
- `comment` (optional): Message to post on the issue alongside the transition

## Constants

- **Jira project:** `EPMICMPAT`
- **Jira URL:** `https://jiraeu.epam.com`

## Status Aliases

Handle these equivalent names (case-insensitive, partial match):

| Canonical | Also matches |
|-----------|--------------|
| `In Analysis` | "analysis" |
| `Ready for Dev` | "ready", "dev" |
| `In Progress` | "in dev", "in progress" |
| `In Build` | "build", "building" |
| `In Code Review` | "code review", "in review" (when from In Progress) |
| `In Review` | "review", "in review" |
| `Failed Build` | "failed", "build fail" |
| `Done` | "closed", "complete" |

## Steps

1. **Fetch available transitions:**
   Call `jira_get_transitions` with `issue_key` to get the list of valid transitions and their IDs for the current ticket status.

2. **Match target status:**
   Find the transition whose name best matches `target_status` using the alias table above.
   If multiple candidates match, prefer the most specific match.
   If no match found, report available transitions and stop.

3. **Apply transition:**
   Call `jira_transition_issue` with `issue_key` and the resolved transition ID.

4. **Post comment (if provided):**
   If `comment` is set, call `jira_add_comment` with `issue_key` and `comment`.

## Output

```
Transitioned: {issue_key}
  From:    {previous_status}
  To:      {target_status}
  ID used: {transition_id}
  Comment: posted | skipped
```

On failure (no matching transition found):
```
ERROR: No transition matching "{target_status}" found for {issue_key}
Current status: {current_status}
Available transitions: {list of names}
```

---

> **Note (EPMICMPAT-236):** This file is the GitHub Copilot CLI variant of `.claude/skills/jira-transition/SKILL.md`. The original Claude Code skill file is the source of truth - when steps change, edit `.claude/skills/jira-transition/SKILL.md` first, then re-run `scripts/convert-skills-to-copilot.ps1`. Frontmatter fields `type`, `invoked_by`, `human_command` are dropped (Copilot CLI ignores them); MCP tool naming is normalized.
