---
name: jira-story-snapshot
description: "Fetch a Jira story and produce a structured snapshot: title, status, acceptance criteria, subtasks, and assignee. Use before starting any dev work or during orchestration to confirm story scope."
---

## Input
- `story_id`: The Jira issue key (e.g., `EPMICMPAT-42`)

## Constants
- **Jira project:** `EPMICMPAT`
- **Jira URL:** `https://jiraeu.epam.com`

## Steps

1. **Fetch story details:**
   Call `jira_get_issue` with the provided `story_id`.

2. **Extract fields:**
   - Title / Summary
   - Status (e.g., `In Progress`, `In Review`, `Done`)
   - Assignee
   - Story Points (if set)
   - Sprint name
   - Description / Acceptance Criteria (look for AC section in description)
   - Labels / Components

3. **Fetch subtasks:**
   If the issue has subtasks, call `jira_get_issue` for each subtask and collect status + summary.

4. **Classify readiness:**
   - `READY TO START` — status is `To Do` or `Open`, has AC defined
   - `IN PROGRESS` — status is `In Progress`
   - `BLOCKED` — has a blocker link or status is `Blocked`
   - `NEEDS CLARIFICATION` — no AC found or description is empty
   - `READY FOR REVIEW` — status is `In Review` or `Code Review`
   - `DONE` — status is `Done` or `Closed`

## Output

```
Story: {story_id} — {title}
Status:     {status emoji} {status}
Assignee:   {name or Unassigned}
Sprint:     {sprint name or None}
Points:     {points or ?}
Readiness:  {classification}

Acceptance Criteria:
  {AC lines or "⚠️ Not defined — clarify before coding"}

Subtasks ({count}):
  ☑ {subtask-id}: {summary} [{status}]
  ☐ {subtask-id}: {summary} [{status}]
  ...

Components: {list}
Labels:     {list}
```

---

> **Note (EPMICMPAT-236):** This file is the GitHub Copilot CLI variant of `.claude/skills/jira-story-snapshot/SKILL.md`. The original Claude Code skill file is the source of truth - when steps change, edit `.claude/skills/jira-story-snapshot/SKILL.md` first, then re-run `scripts/convert-skills-to-copilot.ps1`. Frontmatter fields `type`, `invoked_by`, `human_command` are dropped (Copilot CLI ignores them); MCP tool naming is normalized.
