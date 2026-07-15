---
name: token-usage
description: Show recent Copilot session token usage with optional session-count and agent-name filters.
---

# token-usage

**Skill body** (mirrored from `.claude/commands/token-usage.md`):

Do the following steps in order, using your tools:

## Step 1 — Parse arguments
{user_request} may contain:
- A number (e.g. `10`) → show only the last N **sessions** (by first-entry timestamp)
- An agent name (e.g. `main`, `scout`) → filter to only entries where agent equals that name (case-insensitive)
- Both (e.g. `10 main` or `main 10`) → apply both filters
- Empty → show all data

Parse {user_request} now:
- Extract any integer → call it LIMIT (number of sessions to show); if absent, LIMIT = 0 (no limit)
- Extract any non-integer word → call it AGENT_FILTER; if absent, AGENT_FILTER = ""

## Step 2 — Past sessions
Read `.claude/logs/token-usage.jsonl`. If it exists, parse each line as JSON. These are completed past sessions.

Apply filters:
1. If AGENT_FILTER is set, discard all entries where `agent` does not match (case-insensitive).
2. Group remaining entries by `session_id`. Sort sessions by their earliest `timestamp` ascending.
3. If LIMIT > 0, keep only the **last LIMIT sessions** (i.e. drop the oldest ones until only LIMIT remain).
4. The filtered entry set = all log rows belonging to the kept sessions.

## Step 3 — Display
Show the data using this format:

---
## Token Usage Log

### Per-Session Breakdown
| Timestamp | Agent | Task (preview) | Input | Output | Cache Read | Cache Create | Total | Tool Calls |
|-----------|-------|----------------|-------|--------|------------|--------------|-------|------------|
(one row per entry, most recent first; truncate task to 50 chars; Total = input + output)

### Totals by Session
| Session ID | Agents | Input | Output | Cache Read | Cache Create | Total Tokens | Tool Calls |
|------------|--------|------:|-------:|-----------:|-------------:|-------------:|:----------:|
(group by session_id, sorted by timestamp of first entry ascending; Agents = comma-separated distinct agent names seen in that session; truncate session_id to 8 chars)

### Totals by Agent
| Agent | Sessions | Input | Output | Cache Read | Cache Create | Total Tokens | Tool Calls |
|-------|----------|-------|--------|------------|--------------|--------------|------------|
(group by agent, sorted by total_tokens descending)

### Grand Total
- **Sessions:** N
- **Total tokens:** N  (input + output)
- **Total context processed:** N  (input + cache_read + cache_creation)
- **Cache hit tokens:** N  (these were ~90% cheaper than normal input)
- **Cache creation tokens:** N  (these cost ~25% more than normal input)
- **Total tool calls:** N
---

If LIMIT was applied, append a note: `> Showing last N of M total sessions.`
If AGENT_FILTER was applied, append a note: `> Filtered to agent: AGENT_FILTER`

---

> **Source of truth:** ``.claude/commands/token-usage.md`` - regenerate via ``scripts/convert-commands-to-skills.ps1`` (do not hand-edit this file).
