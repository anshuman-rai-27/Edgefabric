# EdgeFabric Atlas — Multi-Agent System: Architecture, Optimizations & RAG Design

> **Document Status:** Design & Planning
> **Created:** 2026-04-30
> **Scope:** Complete overview of current multi-agent system, identified gaps, all optimization proposals, and RAG architecture design

---

## 1. What Is the Multi-Agent System?

The EdgeFabric Atlas multi-agent system is a set of **role-specialised AI agents** built on Claude Code, each connected to different MCP (Model Context Protocol) servers. Instead of one general-purpose AI handling everything, each agent has a narrow, deep responsibility — with its own system prompt, tool access, and memory. An orchestrator coordinates them for multi-step workflows.

Think of it like a software team: Jira stories go to the Story Manager, pipelines go to DevOps, code goes to the Code Specialist. The orchestrator is the tech lead that delegates across the team.

**Each session**: Claude Code reads `CLAUDE.md` (always loaded), then the agent's own `.claude/agents/{agent}.md`, its memory file (if it has one), and any skills invoked during the session. AGENTS.md files per module are loaded on demand when the agent browses or reads them.

---

## 2. Current Architecture

### 2.1 The 5 Agents + TDD Architect

| Command | Agent | Model | MCP Servers | Responsibility |
|---|---|---|---|---|
| `/story` | Story Manager | Sonnet | jira, confluence | Jira story lifecycle, status transitions, Confluence docs, sprint visibility |
| `/devops` | DevOps Specialist | Sonnet | jenkins, gitlab, azure | CI/CD pipelines, Jenkins builds, GitLab MRs/branches, Azure VM and ACR management |
| `/code` | Code Specialist | Opus | gitlab (read) | Java feature implementation, bug fixes, refactoring, code review across 5 Atlas modules |
| `/quality` | Quality Specialist | Sonnet | sonarqube, gitlab | JUnit 5 tests, SonarQube gate analysis, security review, coverage checks |
| `/orchestrate` | Orchestrator | Sonnet | — (delegates all) | Decomposes multi-step workflows, delegates to specialists via Task tool, synthesises results |
| `/tdd` | TDD Test Architect | Opus | gitlab (read) | Test-first design, generates full test suites BEFORE implementation begins. ⚠️ Currently not wired into orchestrator. |

### 2.2 MCP Servers (Tool Integrations)

| Server | URL / Target | Used By |
|---|---|---|
| gitlab | https://githyd.epam.com | DevOps, Code (read), Quality |
| jenkins | https://jenkinshyd.epam.com/jenkins | DevOps, Orchestrator |
| sonarqube | https://sonarhyd.epam.com | Quality, DevOps |
| jira | https://jiraeu.epam.com — project EPMICMPAT | Story Manager |
| confluence | https://kb.epam.com — space EPMICMP | Story Manager |
| azure | Resource group epm-icmp | DevOps |

### 2.3 Skills System

Skills are **reusable procedure files** (Markdown, stored under `.claude/skills/`) that encapsulate repeated multi-step logic. Instead of re-explaining the same 5-step pipeline check in every task prompt, agents invoke the skill by name. Introduced to eliminate ~63% of duplicated instruction tokens across 13 workflows.

| Skill | What It Does | Token Saving |
|---|---|---|
| `jenkins-branch-status` | Pipeline status check with automatic double-slash encoding for Jenkins, error extraction, failure classification (COMPILE_ERROR / TEST_FAILURE / QUALITY_GATE_FAILURE etc.) | ~1,100 tokens removed from 5 locations |
| `sonarqube-gate-summary` | 4-call SonarQube check (gate + issues + hotspots + metrics), issue triage MUST-FIX vs NICE-TO-FIX, quality score 1–10 formula | ~1,990 tokens removed from 12 locations |
| `read-module-context` | Loads module structure, key classes, hotspots, technical debt, and test inventory from AGENTS.md + directory listing | 8 redundant tool calls eliminated per Story Delivery |

**Skills location:** `.claude/skills/{skill-name}/SKILL.md`

### 2.4 Agent Memory

Memory files are persistent Markdown files under `.claude/agent-memory/{agent}/` that an agent reads at startup and updates at session end. They survive across sessions — the agent "remembers" past decisions, recurring patterns, and known bugs.

| Agent | Memory Status | Current Content |
|---|---|---|
| DevOps Specialist | ✅ Active | Cache-node-1 localhost registration bug, manual image tags on VMs |
| Quality Specialist | ⚠️ Folder exists, mostly empty | — |
| TDD Test Architect | ⚠️ Folder exists, mostly empty | — |
| Code Specialist | ❌ No memory file | — |
| Story Manager | ❌ No memory file | — |

### 2.5 Orchestrated Workflows (13 Total)

| # | Workflow | Trigger Keywords | Agents Used |
|---|---|---|---|
| 1 | Story Delivery | deliver, start story, implement story | Story → Code → DevOps → Quality → Story |
| 2 | Bug Fix | fix bug, EPMICMPAT- + bug | Story → Code → Quality → DevOps → Story |
| 3 | Fix Pipeline | fix pipeline, failing build | DevOps → Code → Quality → DevOps |
| 4 | Review MR | review MR, check MR | DevOps → (Code ‖ Quality) |
| 5 | Sprint Docs | sprint docs, sprint summary | Story → (Quality ‖ DevOps) → Story |
| 6 | Health Check | health, status, dashboard | (DevOps ‖ Quality ‖ Story) parallel |
| 7 | Hotfix | hotfix, emergency fix | DevOps → Code → Quality → DevOps → Story |
| 8 | Post-Deploy Verification | verify deploy, post-deploy | (DevOps ‖ Quality) → Story |
| 9 | Story Estimation | estimate, story points, size | Story → Code → Quality |
| 10 | Quality Debt Cleanup | quality debt, fix code smells | Quality → Code → Quality → DevOps |
| 11 | Release Docs | release docs, release notes | Story → (Quality ‖ DevOps) → Story |
| 12 | Azure Infrastructure Health | azure health, vm health | DevOps |
| 13 | Deploy to Azure | deploy, release to azure | DevOps → Story (confirmation required) |

---

## 3. Current Problems & Gaps

| Problem | Impact | Root Cause |
|---|---|---|
| Code Specialist has no persistent memory | Cold-starts every session — re-discovers recurring patterns, hotspots, known bugs from scratch | No MEMORY.md created for atlas-code-specialist |
| Quality Specialist memory is empty | Re-learns Sonar violation patterns and test conventions every session | Folder created but never populated |
| Story Manager has no memory | Doesn't remember sprint velocity, past page IDs, story patterns | No MEMORY.md created |
| TDD Architect not wired into orchestrator | Test-first workflow only available on direct /tdd command, not part of Story Delivery automation | Agent table in orchestrator does not include tdd-test-architect |
| No RAG — agents browse files cold | Every Code/Quality task starts with 4–6 directory/file reads to find the right code. ~8,000 tokens wasted per task on discovery | No vector index of codebase |
| No auto-update hooks | If RAG were added, there is no mechanism to keep it in sync with code changes — index would go stale | Git post-commit hook not set up |
| Missing skills: MR diff, Jira fetch, Azure pre-deploy | Agents fetch MR diffs and Jira stories inconsistently — different formats, different fields, no deduplication | Skills coverage incomplete — only Jenkins and SonarQube have skills |
| No worktree usage | Working on 2+ stories simultaneously requires stash/unstash. Risk of branch contamination | `.claude/worktrees/` exists but never used |

---

## 4. Optimization Roadmap

### Priority 1 — Agent Memory Expansion (1–2 hours)

Add `MEMORY.md` files to the 3 agents that lack persistent memory. Each agent reads this on startup and updates it at end of session.

**Code Specialist Memory should contain:**
- Recurring complexity hotspots (LRUEvictionStrategy, FailureDetector, ConsistentHashLoadBalancer)
- Project coding patterns (AssertJ `containsEntry` not `containsKey+get`, retry pattern reuse)
- Known bugs that keep recurring (NodeRegistrationManager using localhost instead of NODE_HOST)
- Dependency chain rules (never break hashing-core public API)

**Quality Specialist Memory should contain:**
- Recurring Sonar violations (AssertJ assertion style, map access pattern)
- Test coverage gaps (SWIM singleton rejoin, quorum partial failure, LRU drain under concurrency)
- Module-specific test patterns (quorum mock rules, SWIM state override combos)

**Story Manager Memory should contain:**
- Sprint velocity patterns
- Known Confluence page IDs for past sprints
- Story-to-module mapping history

**Files to create:**
```
.claude/agent-memory/atlas-code-specialist/MEMORY.md
.claude/agent-memory/quality-specialist/MEMORY.md     (populate existing file)
.claude/agent-memory/story-manager/MEMORY.md
```

---

### Priority 2 — Missing Skills (2–3 hours)

| Skill | What It Solves |
|---|---|
| `gitlab-mr-diff` | Standardised MR diff fetch — filters noise (pom version bumps, README), returns structured diff with hotspot flags. Used by both Code and Quality in MR Review workflow. |
| `jira-story-fetch` | Standardised story fetch — title, AC as bullet list, current status, linked PRs, last 3 comments. Eliminates inconsistent story parsing across 4 workflows. |
| `azure-pre-deploy-check` | Pre-deployment gate — checks all 5 VMs running, latest ACR tag matches branch, SR health endpoint. Returns GO/NO-GO. Used by Deploy to Azure and Post-Deploy Verification workflows. |

**Files to create:**
```
.claude/skills/gitlab-mr-diff/SKILL.md
.claude/skills/jira-story-fetch/SKILL.md
.claude/skills/azure-pre-deploy-check/SKILL.md
```

---

### Priority 3 — TDD Architect Integration (30 minutes)

The TDD Test Architect agent exists (`.claude/agents/tdd-test-architect.md`) but is not in the orchestrator's routing table. Add it and create a new pre-implementation workflow:

```
/orchestrate test story EPMICMPAT-{N}

Steps:
  1. Story Manager: Fetch story + AC from Jira
  2. TDD Architect: Analyse AC → generate comprehensive test cases first
  3. Code Specialist: Implement against generated tests
  4. Quality Specialist: Verify all tests pass + coverage gate
```

---

### Priority 4 — RAG System (4–8 hours)

Full design documented in Section 5. Key outcome: agents go from ~6 tool calls to find the right code down to ~2 tool calls (query RAG + read 1 targeted file).

**Files to create:**
```
.claude/mcp-servers/rag-indexer.mjs     ← parses Java/MD, builds index
.claude/mcp-servers/rag-mcp.mjs         ← MCP server exposing search_codebase tool
.git/hooks/post-commit                  ← git hook: re-index changed files after commit
.claude/rag-index/                      ← index storage (gitignored)
```

---

### Priority 5 — Worktrees for Parallel Stories (1 hour)

Use `.claude/worktrees/` (already created) with git worktree commands so multiple stories can be worked on simultaneously without branch conflicts. The orchestrator already has `EnterWorktree` / `ExitWorktree` in its tool list.

```bash
git worktree add .claude/worktrees/EPMICMPAT-42 feature/EPMICMPAT-42-lru-eviction
git worktree add .claude/worktrees/EPMICMPAT-55 feature/EPMICMPAT-55-quorum-timeout
# Agents work in isolation — no stash/unstash, no cross-story contamination
```

---

## 5. RAG System — Full Design

### 5.1 What Problem RAG Solves

Without RAG, when the Code Specialist receives a task like *"fix the node deregistration bug after graceful stop"*, it must:
1. List `cache-node-service/src/main/java/` directories (2 tool calls)
2. Read AGENTS.md (1 call)
3. Read 3–4 possibly-relevant files (3–4 calls)

Total: ~6 tool calls, ~8,000 tokens of file content — most of it irrelevant.

With RAG: query `search_codebase("graceful node deregistration")` → gets back `ServiceRegistryNotifier.onMemberDead` at the exact file path. Agent reads only that 1 file. Total: ~2 tool calls, ~1,500 tokens.

---

### 5.2 The Core Design Concept

> **RAG for this project is NOT "find code similar to my code".
> It is "find code relevant to my natural language query".**

The agent queries using domain language:
- *"graceful leave deregistration"*
- *"MEMBER_LEFT event handling"*
- *"quorum write partial failure"*

The RAG engine matches these queries against **descriptions stored alongside each code chunk** — not the raw code itself. The descriptions are what enables the match.

---

### 5.3 Challenge 1 — Staleness (When Files Change or Are Deleted)

**Problem:** When agent implements a feature — adds methods, renames classes, deletes dead code — the index still contains old chunks. You have both stale and fresh data with no way to distinguish them.

**Solution: Git as source of truth + content hashing + git post-commit hook**

```
How it works:
─────────────────────────────────────────────────────────────────
1. Every chunk stores fileHash (SHA-256 of entire file at index time)

2. .git/hooks/post-commit fires after every `git commit`
   ↓
   git diff-tree --name-only HEAD → which .java and .md files changed?
   ↓
   node rag-indexer.mjs --changed
   ↓
   For each changed file:
     - Read current file → compute new fileHash
     - DELETE all old chunks where id starts with this filepath
     - RE-PARSE current file → ADD new chunks
   
   For each deleted file (--diff-filter=D):
     - DELETE all chunks for that filepath
     - No orphans possible

3. Safety net on every query:
   MCP server spot-checks top results:
   sha256(current file) vs stored fileHash
   → mismatch: mark result [STALE], queue background re-index
─────────────────────────────────────────────────────────────────
```

**Key insight:** The index only reflects committed code. Uncommitted work-in-progress is NOT indexed. The hook ensures no commit leaves the index stale for more than ~1 second.

---

### 5.4 Challenge 2 — What to Store & How Retrieval Works

#### Document Schema — One Record Per Method

```
CHUNK EXAMPLE: ServiceRegistryNotifier.onMemberDead
──────────────────────────────────────────────────────────────────
id:           cache-node-service:ServiceRegistryNotifier:onMemberDead
filepath:     cache-node-service/src/main/java/.../ServiceRegistryNotifier.java
module:       cache-node-service
type:         java-method
className:    ServiceRegistryNotifier
methodName:   onMemberDead

★ description: "Async Spring event listener for MembershipEvent. Handles
               MEMBER_DEAD and MEMBER_LEFT event types. Null-guard on member
               reference. Triggers service registry HTTP deregistration with
               retry using incarnation matching."
               ↑ THIS IS THE PRIMARY SEARCH FIELD

★ keywords:   "onMemberDead MembershipEvent MEMBER_DEAD MEMBER_LEFT
               EventListener Async nodeId incarnation deregister retry
               notifyServiceRegistryWithRetry onMemberDead_shouldTrigger
               NotificationForLeftEvent"
               ↑ BOOSTED 3× IN SEARCH — extracted Java identifiers

code_snippet:  first 30 lines of method   ← returned to agent

fileHash:      a3f9c2b1...                ← staleness detection
indexedAt:     2026-04-30T10:00Z
──────────────────────────────────────────────────────────────────
```

#### How Descriptions Are Generated (No AI Required at Index Time)

```
Input: @Async @EventListener public void onMemberDead(MembershipEvent event) { ... }

Step 1: Extract javadoc /** ... */ above method → primary description
        (if none → skip to step 2)

Step 2: Build from annotations + signature:
        "@Async @EventListener public void onMemberDead(MembershipEvent event)"
        → "Async Spring event listener for MembershipEvent"

Step 3: Scan method body for key identifiers:
        • MEMBER_DEAD, MEMBER_LEFT         → add to description
        • notifyServiceRegistryWithRetry   → add to keywords
        • null-guard pattern               → add "guards null member" to description

Step 4: Find test methods that test this method:
        ServiceRegistryNotifierTest:
          "onMemberDead_shouldTriggerNotificationForLeftEvent"
          ↑ Test names describe behavior — goldmine for descriptions

Step 5: Extract Spring annotations:
        @EventListener, @Async, @Component → add to keywords
```

#### How BM25 Retrieval Works (Step by Step)

```
Agent Query: "graceful node deregistration after docker stop"
                            ↓
            RAG MCP Server tokenizes query:
            ["graceful", "node", "deregistration", "stop"]
                            ↓
            BM25 search across all chunks
            Boost: keywords×3, description×2, code×1
                            ↓
            Scoring:
            ┌──────────────────────────────────────────────┐
            │ Score 9.2: ServiceRegistryNotifier:onMemberDead │
            │   "deregistration" in description ✓             │
            │   "MEMBER_LEFT" ≈ "graceful stop" in keywords ✓ │
            │   "node" in keywords ✓                          │
            ├──────────────────────────────────────────────┤
            │ Score 7.1: FailureDetector:markSelfLeft         │
            │   "MEMBER_LEFT", "left" ≈ "stop" via prefix ✓  │
            ├──────────────────────────────────────────────┤
            │ Score 5.8: AGENTS.md SWIM section               │
            │   "graceful leave" in section text ✓            │
            └──────────────────────────────────────────────┘
                            ↓
            Freshness check per result:
            sha256(ServiceRegistryNotifier.java) == stored fileHash? → FRESH ✓
                            ↓
            Returns to agent:
            filepath + className + methodName + description + code_snippet + score
                            ↓
            Agent reads 1 targeted file instead of browsing 4 directories
```

---

### 5.5 Challenge 3 — Auto-Update Without Manual Intervention

**Solution: Standard git `post-commit` hook (NOT Claude Code hooks)**

**Why git hook, not Claude hook:**

| | Git post-commit hook | Claude Code hook |
|---|---|---|
| When it fires | After every `git commit` — exactly when code is finalised | After every tool call — too frequent, fires on every file save |
| What it knows | Exact list of changed files from git's diff | Doesn't know which files changed in a commit |
| Setup | One-time, works for all users who clone the repo | Requires Claude Code config, per-user |
| Overhead | Runs `node rag-indexer.mjs --changed` in <1 second | Would require full re-scan or complex change tracking |

**Hook implementation:**

```bash
#!/bin/sh
# .git/hooks/post-commit
# Re-indexes only the .java and .md files changed in this commit.

CHANGED=$(git diff-tree --no-commit-id -r --name-only HEAD | grep -E '\.(java|md)$')
DELETED=$(git diff-tree --no-commit-id -r --name-only --diff-filter=D HEAD | grep -E '\.(java|md)$')

if [ -n "$CHANGED" ] || [ -n "$DELETED" ]; then
  node "$(git rev-parse --show-toplevel)/.claude/mcp-servers/rag-indexer.mjs" --changed
fi
```

---

### 5.6 Search Type: BM25 vs Semantic Embeddings

| Query Type | Example | BM25 Sufficient? | Embeddings Needed? |
|---|---|---|---|
| Symbol name | "ServiceRegistryNotifier" | ✅ Exact match | No |
| Method name | "onMemberDead" | ✅ Exact match | No |
| Annotation pattern | "EventListener Async" | ✅ Keyword match | No |
| Domain concept | "graceful leave deregistration" | ✅ Via description + keywords | No |
| Behaviour question | "why nodes stay registered after stop" | ⚠️ Partial match | Would help |
| Pure natural language | "what happens when a pod crashes" | ❌ No Java match | Required |

**Decision: BM25 (MiniSearch) is sufficient for this project.**

Agents (Code Specialist, Quality Specialist) already speak domain language — they say "MEMBER_DEAD deregistration" not "pod crashes". BM25 on keyword-enriched descriptions handles all realistic agent query patterns. Embeddings would require: an API key (OpenAI) or a local model download (~80MB), adding complexity for marginal benefit.

**MiniSearch** (pure JavaScript, BM25, no external server, no API key, ~50KB) is the recommended library.

---

### 5.7 Architecture Diagrams (Mermaid)

**Full System Overview:**

```mermaid
flowchart TD
  subgraph GIT["Git Repository"]
    JAVA["Java Source Files"] 
    MD["Markdown Docs AGENTS.md, docs/"]
    HOOK[".git/hooks/post-commit"]
  end
  subgraph INDEXING["Indexing Pipeline"]
    PARSER["Parser: Java by method / MD by heading"]
    DESC["Description Builder: javadoc + signature + test names"]
    KW["Keyword Extractor: identifiers, annotations, enums"]
    CHUNK["Chunk: id, filepath, description, keywords, snippet, fileHash"]
  end
  subgraph STORE["Index"]
    JSON["index.json (local, gitignored)"]
    MINI["MiniSearch BM25 (in-memory)"]
  end
  subgraph MCP["RAG MCP Server"]
    TOOL["search_codebase(query, top_k, filter)"]
    FRESH["Freshness Check"]
    RESULT["filepath + snippet + score"]
  end
  JAVA --> HOOK --> PARSER
  MD --> HOOK
  PARSER --> DESC --> CHUNK
  PARSER --> KW --> CHUNK
  CHUNK --> JSON --> MINI
  TOOL --> MINI --> FRESH --> RESULT
```

**Retrieval Sequence:**

```mermaid
sequenceDiagram
  actor Agent
  participant MCP as RAG MCP Server
  participant BM25 as MiniSearch BM25
  participant FS as File System

  Agent->>MCP: search_codebase("graceful node deregistration")
  MCP->>BM25: search with boost keywords:3, description:2
  Note over BM25: Score 9.2: onMemberDead
  Note over BM25: Score 7.1: markSelfLeft
  BM25-->>MCP: top candidates
  MCP->>FS: sha256(file) vs stored fileHash
  FS-->>MCP: FRESH
  MCP-->>Agent: filepath + description + code snippet
  Note over Agent: Reads 1 file instead of browsing 4 dirs
```

**Staleness Flow:**

```mermaid
flowchart TD
  MODIFY["Agent commits: updates onMemberDead, deletes notifyWithRetry"] 
  HOOK["post-commit hook fires"]
  DIFF["git diff-tree → ServiceRegistryNotifier.java MODIFIED"]
  READ["Read current file → fileHash changed: a3f9 → b4f8"]
  DELETE["DELETE old chunks: onMemberDead, notifyWithRetry"]
  ADD["ADD new chunks: onMemberDead (updated)"]
  DONE["index.json updated — no orphans, no stale data"]
  
  MODIFY --> HOOK --> DIFF --> READ --> DELETE --> ADD --> DONE
```

---

## 6. Token Savings Summary

| Optimization | Before | After | Saving |
|---|---|---|---|
| Skills (already done) | ~14,080 tokens duplicated instructions across 13 workflows | ~5,280 (skill references) | ~8,800 tokens per workflow cycle (~63%) |
| Agent Memory (proposed) | Agent re-discovers hotspots, conventions, violations each session | Loads pre-accumulated knowledge on startup | 3–5 tool calls eliminated per task |
| RAG (proposed) | ~6 tool calls, ~8,000 tokens to find right code | ~2 tool calls, ~1,500 tokens | ~6,500 tokens per code task |
| **Combined (typical sprint — 21 workflow runs)** | **~68,200 tokens** | **~18,000 tokens** | **~50,000 tokens saved (~73%)** |

---

## 7. Priority Matrix

| Priority | Optimization | Effort | Impact | Status |
|---|---|---|---|---|
| 🔴 1 | Agent Memory for Code + Quality + Story agents | 1–2 hours | Eliminates cold-start re-discovery every session | Not started |
| 🔴 2 | 3 missing skills (MR diff, Jira fetch, Azure pre-deploy) | 2–3 hours | Consistent output formats, less per-workflow duplication | Not started |
| 🟡 3 | TDD Architect → orchestrator integration | 30 minutes | Test-first story delivery workflow | Not started |
| 🟡 4 | RAG system (indexer + MCP + git hook) | 4–8 hours | 75% fewer file-browsing calls on code tasks | Architecture designed |
| 🟢 5 | Worktrees for parallel story development | 1 hour | Clean isolation for concurrent story work | Infrastructure exists |

---

## 8. File Map

| File | Purpose |
|---|---|
| `.claude/agents/*.md` | Agent system prompts — identity, tools, rules, delegation boundaries |
| `.claude/skills/*/SKILL.md` | Reusable procedure definitions invoked by skill name |
| `.claude/agent-memory/{agent}/MEMORY.md` | Persistent cross-session memory per agent |
| `.claude/commands/*.md` | Slash command implementations (/story, /code, /devops, etc.) |
| `.claude/mcp-servers/*.mjs` | Custom MCP servers (Jenkins, Jira, Confluence, SonarQube, RAG) |
| `mcp.json` | MCP server registration — connects Claude Code to all tool integrations |
| `CLAUDE.md` | Always-loaded project context (Jenkins path, GitLab repo, SonarQube key, etc.) |
| `{module}/AGENTS.md` | Per-module architecture context — hotspots, debt, API surfaces |
| `.git/hooks/post-commit` | (Proposed) Triggers RAG re-index after each commit |
| `.claude/mcp-servers/rag-indexer.mjs` | (Proposed) Parses Java/MD files, builds index.json |
| `.claude/mcp-servers/rag-mcp.mjs` | (Proposed) MCP server exposing search_codebase to agents |
| `.claude/rag-index/index.json` | (Proposed) Vector index storage — gitignored |

