---
name: confluence-publish
description: "Publishes a structured implementation page to Confluence under the Atlas parent (2744702484). Checks for an existing page to avoid duplicates, then creates or updates with a consistent format covering requirements, task plan, architecture decisions, and risk register."
---

## Input

- `issue_id`: Jira issue key (e.g., `EPMICMPAT-225`)
- `title`: Story title (e.g., `Implement DELETE /cache/{key} endpoint`)
- `plan_path`: Absolute path to `plan.json`
- `requirement_path`: Absolute path to `requirement.json`
- `architecture_path` (optional): Absolute path to `architecture.json` — include ADR section if present

## Constants

- **Confluence space:** `EPMICMP`
- **Atlas parent page ID:** `2744702484`
- **Atlas parent URL:** `https://kb.epam.com`
- **Page title format:** `{issue_id}: {title} - Implementation`

## Steps

1. **Duplicate check:**
   Call `confluence_search_pages` with CQL:
   ```
   space = EPMICMP AND title = "{issue_id}: {title} - Implementation"
   ```
   - If a page is found: extract its `pageId` and `versionNumber` for update.
   - If not found: proceed with creation.

2. **Read input files:**
   Read `plan.json` and `requirement.json`. Read `architecture.json` if `architecture_path` is provided.

3. **Build page content in Confluence storage format:**

   Structure the page with the following sections (in order):

   **Summary**
   One-paragraph summary from `requirement.json.summary`.

   **Acceptance Criteria**
   Bulleted task-list from `requirement.json.acceptance_criteria`. Mark each as unchecked `☐`.

   **Task Plan**
   Table with columns: Task ID | Agent | Description | Effort | Status.
   Populated from `plan.json.tasks`.

   **Architecture Decisions** *(only if `architecture.json` provided)*
   For each ADR: Decision title, rationale, trade-offs considered.

   **Risk Register**
   Table with columns: Risk | Mitigation | Likelihood.
   Populated from `requirement.json.risks`.

   **Metadata**
   Run ID, analyst model, timestamp, Jira link, Jenkins build link (if available).

4. **Create or update:**
   - No existing page: call `confluence_create_page` with `spaceKey: EPMICMP`, `parentId: 2744702484`, `title`, `body`.
   - Existing page found: call `confluence_update_page` with `pageId`, `title`, `body`, `versionNumber: {current + 1}`.

## Output

```
Confluence Page: {issue_id}: {title} - Implementation
Action:  CREATED | UPDATED (v{N} → v{N+1})
URL:     https://kb.epam.com/spaces/EPMICMP/pages/{page_id}
Parent:  ATLAS (2744702484)

Sections published:
  ✅ Summary
  ✅ Acceptance Criteria ({N} items)
  ✅ Task Plan ({N} tasks)
  ✅ Architecture Decisions ({N} ADRs) | ⏭ Skipped (no architecture.json)
  ✅ Risk Register ({N} risks)
  ✅ Metadata
```

---

> **Note (EPMICMPAT-236):** This file is the GitHub Copilot CLI variant of `.claude/skills/confluence-publish/SKILL.md`. The original Claude Code skill file is the source of truth - when steps change, edit `.claude/skills/confluence-publish/SKILL.md` first, then re-run `scripts/convert-skills-to-copilot.ps1`. Frontmatter fields `type`, `invoked_by`, `human_command` are dropped (Copilot CLI ignores them); MCP tool naming is normalized.
