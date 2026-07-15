# AI-Driven SDLC System — Complete Beginner's Guide

> **Audience**: Interns, new joiners, anyone who wants to understand how AI agents deliver features automatically.
> **Project**: EdgeFabric Atlas — a distributed caching system on Azure.

---

## Table of Contents

1. [The Big Picture — What Is This?](#1-the-big-picture)
2. [Real-World Analogy](#2-real-world-analogy)
3. [Architecture Diagram](#3-architecture-diagram)
4. [Every Component Explained](#4-every-component-explained)
5. [How feature.yaml Works — Stage by Stage](#5-featureyaml-deep-dive)
6. [Workflow Execution — Step by Step Trace](#6-workflow-trace)
7. [Human Approval Gates](#7-human-approval-gates)
8. [State & Memory — How Agents Remember](#8-state-and-memory)
9. [Token Optimization — How Context is Managed](#9-token-optimization)
10. [MCP Tools — How Agents Talk to External Systems](#10-mcp-tools)
11. [Problems Found & Improvements](#11-problems-and-improvements)
12. [Glossary](#12-glossary)
13. [Interview-Ready Summary](#13-interview-ready-summary)

---

## 1. The Big Picture

Imagine you have a **virtual software team** where every role (product analyst, architect, developer, tester, reviewer, DevOps engineer) is played by an AI agent. A human (you) only needs to:

1. Give a Jira ticket ID
2. Answer a few clarification questions
3. Approve at 3 checkpoints

The AI does everything else: reads the ticket, plans the work, writes code, writes tests, checks quality, commits, builds, and raises a merge request.

```
YOU (Human)                          AI SYSTEM
────────────                         ──────────
"Deliver EPMICMPAT-42"  ──────►     Orchestrator picks workflow
                                     ↓
"Looks good, approve"   ◄──────     Shows plan for approval
                         ──────►     Writes code + tests
"Approve pipeline"      ◄──────     Shows quality results
                         ──────►     Commits, builds, raises MR
Done! MR !123 ready     ◄──────     Updates Jira to "In Review"
```

---

## 2. Real-World Analogy

Think of it like a **restaurant kitchen**:

| Restaurant Role | AI Agent | What They Do |
|-----------------|----------|--------------|
| Waiter (takes order) | **Analyst** | Gets requirements from Jira, asks clarifying questions |
| Sous Chef (finds ingredients) | **Scout** | Explores codebase, finds relevant files |
| Head Chef (plans menu) | **Planner** | Breaks work into tasks, creates execution plan |
| Food Critic (checks recipe) | **Reviewer** | Validates the plan before cooking starts |
| Line Cook (cooks food) | **Coder** | Writes the actual Java code |
| Taste Tester | **Tester** | Writes and runs tests (before AND after coding) |
| Health Inspector | **Guardian** | Runs SonarQube, checks quality, security |
| Delivery Driver | **Pipeline-Ops** | Commits code, triggers Jenkins build, raises MR |
| Restaurant Manager | **Orchestrator** | Coordinates everyone, decides who works when |

The **customer (you)** only approves at 3 points:
1. "Is this the right dish?" (plan approval)
2. "Does it taste good?" (quality approval)  
3. "Ready to serve?" (MR approval)

---

## 3. Architecture Diagram

```
┌─────────────────────────────────────────────────────────────────────┐
│                        .claude/ FOLDER                                │
├─────────────────────────────────────────────────────────────────────┤
│                                                                      │
│  ┌──────────────┐     ┌──────────────┐     ┌──────────────────┐    │
│  │  commands/    │     │   agents/     │     │   skills/         │    │
│  │              │     │              │     │                  │    │
│  │ orchestrate  │────►│ analyst.md   │     │ maven-test-runner│    │
│  │ code         │     │ scout.md     │     │ jenkins-status   │    │
│  │ devops       │     │ planner.md   │     │ sonarqube-gate   │    │
│  │ quality      │     │ coder.md     │     │ git-commit-push  │    │
│  │ story        │     │ tester.md    │     │ jira-transition  │    │
│  │ ...          │     │ guardian.md  │     │ confluence-pub   │    │
│  └──────────────┘     │ reviewer.md  │     └────────┬─────────┘    │
│                       │ pipeline-ops │              │              │
│                       │ architect.md │              │ (procedural  │
│                       └──────┬───────┘              │  recipes)    │
│                              │                      │              │
│  ┌──────────────┐           │ (agent definitions)  │              │
│  │  workflows/   │           │                      │              │
│  │              │           ▼                      ▼              │
│  │ feature.yaml │    ┌─────────────────────────────────┐          │
│  │ hotfix.yaml  │    │     ORCHESTRATOR (orchestrate.md)│          │
│  │ spike.yaml   │    │                                  │          │
│  │ release.yaml │    │  Selects workflow → calls agents │          │
│  │ simple-bug.. │    │  in sequence → manages gates    │          │
│  │ complex-f..  │    └──────────────┬──────────────────┘          │
│  └──────────────┘                   │                              │
│                                     ▼                              │
│  ┌──────────────┐    ┌─────────────────────────────────┐          │
│  │ agent-memory/ │    │   .agents/state/run-YYYYMMDD-*  │          │
│  │              │    │                                  │          │
│  │ guardian/    │    │  requirement.json                │          │
│  │   MEMORY.md  │    │  context_snapshot.json           │          │
│  │   *.md       │    │  plan.json + api_contract.json   │          │
│  └──────────────┘    │  review.json                     │          │
│                      │  test_report.json                │          │
│  ┌──────────────┐    │  changes.json                    │          │
│  │ mcp-servers/  │    │  quality_report.json             │          │
│  │              │    │  pipeline_status.json            │          │
│  │ jira-mcp.mjs │    └─────────────────────────────────┘          │
│  │ jenkins-mcp  │                                                  │
│  │ sonar-mcp    │    ┌──────────────┐                              │
│  │ confluence   │    │   hooks/      │                              │
│  └──────────────┘    │ post-tool-use │ ← logs every file change    │
│                      └──────────────┘                              │
└─────────────────────────────────────────────────────────────────────┘
```

---

## 4. Every Component Explained

### 4.1 Agents (`agents/*.md`)

Each `.md` file defines a **specialist AI persona** with:
- **Name** — unique identifier (e.g., `analyst`, `coder`)
- **Description** — what it does
- **Tools** — which MCP tools it can access (e.g., Jira, Git, SonarQube)
- **Model** — which AI model to use (`sonnet` for complex, `haiku` for simple tasks)
- **Responsibilities** — detailed instructions on how to behave

**Think of agents as job descriptions.** The agent file doesn't DO anything — it tells the AI what role to play when summoned.

| Agent | Model | Purpose |
|-------|-------|---------|
| analyst | sonnet | Fetches Jira story, interviews human, classifies complexity |
| scout | haiku (cheap) | Searches codebase, maps files — a research assistant |
| planner | sonnet | Breaks work into task DAG with TDD ordering |
| architect | sonnet | Makes design decisions for complex features |
| reviewer | sonnet | Validates plans, publishes to Confluence |
| coder | sonnet | Writes Java implementation code |
| tester | sonnet | Writes JUnit tests (before AND after coding) |
| guardian | sonnet | Quality gate: SonarQube, security, coverage |
| pipeline-ops | sonnet | Git commit, Jenkins build, GitLab MR |

### 4.2 Subagents

Subagents = agents called by other agents. The **Scout** is the primary subagent — any agent can invoke it to explore code without reading the whole repo themselves.

```
Coder needs to know how CacheService works
  → Coder calls Scout (subagent)
    → Scout uses Grep/Glob to find CacheService.java
    → Scout returns: "File at /cache-node-service/src/.../CacheService.java, methods: get(), put(), evict()"
  → Coder uses that info to write code
```

**Key rule**: Each agent gets max 1-3 Scout calls to prevent token waste.

### 4.3 Workflows (`agents/workflows/*.yaml`)

Workflows are **recipes** — they define the exact sequence of stages for different types of work:

| Workflow | When Used | Stages |
|----------|-----------|--------|
| `simple-bugfix.yaml` | Simple 1-file fix | analyst → scout → coder → tester → guardian → pipeline |
| `feature.yaml` | Medium feature | analyst → scout → planner → reviewer → GATE → tester(TDD) → coder → tester(coverage) → guardian → pipeline |
| `complex-feature.yaml` | Big feature | Same as feature + architect + batched execution |
| `hotfix.yaml` | Production emergency | analyst → coder → smoke test → pipeline (fast-track) |
| `spike.yaml` | Research/POC | analyst → scout → document findings |
| `release.yaml` | Version release | tag → build → deploy → verify |

### 4.4 `feature.yaml` — The Main Workflow

This is the **blueprint for delivering a medium-complexity feature**. It has 13 stages:

```
requirements → context_scout → planning → review_plan → GATE-1 (human)
    → [kb_publish ∥ tdd_tests] → implementation → coverage_tests
    → quality → GATE-2 (human) → pipeline → GATE-3 (human) → raise_mr
```

Each stage specifies:
- Which agent runs it
- What inputs it needs (files from previous stages)
- What outputs it produces
- What happens on failure (retry or loop back)
- Sprint status update (Jira transition)

### 4.5 Commands (`commands/*.md`)

Commands are **entry points** — what the human types to trigger things:

| Command | What It Does |
|---------|--------------|
| `/orchestrate deliver EPMICMPAT-42` | Full feature delivery |
| `/code fix NPE in CacheNode` | Direct coding task |
| `/quality check gate` | SonarQube quality check |
| `/devops status` | Pipeline status |
| `/story EPMICMPAT-42` | Fetch story details |

The **orchestrate** command is special — it's a 850-line mega-prompt that contains ALL workflow logic inline.

### 4.6 Skills (`skills/*/SKILL.md`)

Skills are **reusable procedures** — step-by-step recipes for common operations:

| Skill | What It Does |
|-------|--------------|
| `maven-test-runner` | Run Maven tests, extract coverage |
| `jenkins-branch-status` | Check Jenkins build status |
| `sonarqube-gate-summary` | Get quality gate results |
| `git-commit-push` | Stage files, commit, push |
| `jira-transition` | Move Jira ticket status |
| `confluence-publish` | Publish docs to Confluence |
| `pipeline-monitor` | Poll Jenkins every 4 min until done |

**How it works**: An agent reads the skill's `SKILL.md` and follows the steps using its tools. Like following a cooking recipe.

### 4.7 MCP (Model Context Protocol)

MCP servers are **bridges** between the AI and external systems:

```
AI Agent  ──MCP──►  Jira (read/update tickets)
AI Agent  ──MCP──►  Jenkins (trigger builds, check status)
AI Agent  ──MCP──►  GitLab (create MR, read code)
AI Agent  ──MCP──►  SonarQube (quality metrics)
AI Agent  ──MCP──►  Azure (check VMs)
AI Agent  ──MCP──►  Confluence (publish docs)
```

Each MCP server is a Node.js script (`mcp-servers/*.mjs`) that translates AI tool calls into API requests.

### 4.8 Orchestration

The orchestrator (`commands/orchestrate.md`) is the **brain**:

1. Receives user request (e.g., "deliver EPMICMPAT-42")
2. Calls Analyst to classify complexity
3. **Selects workflow** based on classification:
   - simple → SIMPLE-BUGFIX
   - medium → FEATURE
   - complex → COMPLEX-FEATURE
   - hotfix/release/spike → specialized workflows
4. Executes stages one by one, passing artifacts between agents
5. Pauses at human gates for approval
6. Handles failures with retries

### 4.9 Memory / State Handling

**Three types of memory exist:**

| Type | Location | Purpose | Persistence |
|------|----------|---------|-------------|
| **Run state** | `.agents/state/run-YYYYMMDD-{issue}/*.json` | Artifacts for current workflow | Per-run (temporary) |
| **Agent memory** | `.claude/agent-memory/{agent}/*.md` | Lessons learned across runs | Permanent |
| **Hooks log** | `.claude/hooks/change-log.txt` | Every file change timestamped | Permanent |

**Run state** is the critical one — each stage writes a JSON file that the next stage reads:

```
Stage 1 (Analyst)  → writes requirement.json
Stage 2 (Scout)    → reads requirement.json, writes context_snapshot.json
Stage 3 (Planner)  → reads both, writes plan.json + api_contract.json
Stage 4 (Coder)    → reads all above, writes changes.json
...
```

### 4.10 Context Passing

Agents do NOT re-read the entire codebase. Instead:

```
┌─────────────┐     requirement.json      ┌──────────┐
│   Analyst    │ ──────────────────────► │  Scout    │
└─────────────┘                          └─────┬─────┘
                                               │
                                    context_snapshot.json
                                               │
                    ┌──────────────────────────┼──────────────────────┐
                    ▼                          ▼                      ▼
              ┌──────────┐            ┌──────────┐            ┌──────────┐
              │ Planner   │            │  Tester   │            │  Coder   │
              └──────────┘            └──────────┘            └──────────┘
```

The **context_snapshot.json** is the key optimization — Scout reads the codebase ONCE and creates a summary that ALL downstream agents reuse.

### 4.11 Task Delegation

The orchestrator delegates by calling `Agent(subagent_type="coder")` with a detailed prompt. Each call spawns a fresh AI session with:
- The agent's `.md` definition (persona + tools)
- The task-specific prompt (what to do now)
- Access to read state files from the state directory

### 4.12 Approval Gates & Human-in-the-Loop

Three mandatory human checkpoints in the FEATURE workflow:

| Gate | What You See | Options | Purpose |
|------|-------------|---------|---------|
| GATE-1 | Plan summary, tasks, risks | Approve / Reject with feedback | Prevent wrong implementation |
| GATE-2 | Quality results, changed files | Approve / Reject with feedback | Prevent bad code from building |
| GATE-3 | Build status, branch name | Approve / Cancel | Prevent unwanted MR |

**How they work:**
1. Orchestrator formats a summary from state files
2. Calls `AskUserQuestion` (pauses execution)
3. Human responds
4. On "Approve" → next stage runs
5. On "Reject" → loops back (with feedback) to a previous stage

---

## 5. feature.yaml Deep Dive

### Stage-by-Stage Breakdown

```yaml
stages:
  - id: requirements          # STAGE 1
    agent: analyst
```

**What happens**: Analyst fetches Jira ticket EPMICMPAT-42, checks if acceptance criteria are clear, asks you up to 3 rounds of questions if anything is unclear, classifies as "medium complexity".

**Output**: `requirement.json` — contains title, ACs, risks, complexity, affected modules.

---

```yaml
  - id: context_scout         # STAGE 2
    agent: scout
```

**What happens**: Scout reads `requirement.json`, then uses Grep/Glob to find the relevant source files (max 8 files). Maps public methods, constructors, exceptions. Finds existing test patterns.

**Output**: `context_snapshot.json` — a compact summary of everything downstream agents need to know about the codebase.

**Why this matters**: Without this, every agent would need to search the codebase independently (expensive, slow, wastes tokens).

---

```yaml
  - id: planning              # STAGE 3
    agent: planner
    can_call: [scout]         # Can invoke scout as subagent
```

**What happens**: Planner reads requirements + context snapshot, decomposes the feature into atomic tasks ordered as a DAG (Directed Acyclic Graph). TDD ordering = tests are written BEFORE code.

**Outputs**: 
- `plan.json` — task list with dependencies, effort estimates
- `api_contract.json` — exact method signatures the coder must implement

---

```yaml
  - id: review_plan           # STAGE 4
    agent: reviewer
    on_reject:
      goto: planning          # ← RETRY LOGIC
      max_retries: 1
```

**What happens**: Reviewer validates the plan — are all ACs covered? Is the DAG valid? Are tasks small enough (<100 LOC)?

**On rejection**: Loops back to planner with feedback (max 1 retry).

---

```yaml
  - id: human_gate_1          # STAGE 5 — HUMAN APPROVAL
    type: human_approval
    on_reject:
      goto: requirements
      max_retries: 2
```

**What happens**: You see the full plan summary and say "Approve" or "Reject with feedback". If rejected, the whole analysis restarts (max 2 times).

---

```yaml
  - id: kb_publish            # STAGE 6a (parallel)
    parallel_group: post_gate1
  - id: tdd_tests             # STAGE 6b (parallel)
    parallel_group: post_gate1
```

**What happens**: TWO things happen simultaneously:
1. Reviewer publishes the plan to Confluence (documentation)
2. Tester writes FAILING tests from the acceptance criteria (TDD)

**Why parallel?** They don't depend on each other — saves time.

---

```yaml
  - id: implementation        # STAGE 7
    agent: coder
    foreach: plan.batches     # Executes per batch
    depends_on: [kb_publish, tdd_tests]
```

**What happens**: Coder reads the failing tests and implements MINIMUM code to make them pass. Runs tests after each change. Never touches test files.

---

```yaml
  - id: coverage_tests        # STAGE 8
    agent: tester
    mode: post_coding
```

**What happens**: Tester adds edge cases, boundary tests, regression tests. Targets ≥80% coverage on new code.

---

```yaml
  - id: quality               # STAGE 9
    agent: guardian
    on_fail:
      goto: implementation
      max_retries: 2
```

**What happens**: Guardian runs SonarQube, checks coverage, security, linting. If FAIL → sends coder back to fix (max 2 retries).

---

```yaml
  - id: human_gate_2          # STAGE 10 — HUMAN APPROVAL
  - id: pipeline              # STAGE 11 — commit + build
  - id: human_gate_3          # STAGE 12 — HUMAN APPROVAL
  - id: raise_mr              # STAGE 13 — create merge request
```

---

### Retry & Failure Handling Flow

```
                    ┌─────────┐
                    │ Planner │
                    └────┬────┘
                         │
                         ▼
                    ┌──────────┐  REJECT (max 1)
                    │ Reviewer │ ─────────────────┐
                    └────┬─────┘                  │
                         │ APPROVE                │
                         ▼                        ▼
                    ┌──────────┐           ┌──────────┐
                    │ GATE-1   │           │ Planner  │ (with review.json feedback)
                    └────┬─────┘           └──────────┘
                         │ REJECT (max 2)
                         ▼
                    ┌──────────┐
                    │ Analyst  │ (restart with human feedback)
                    └──────────┘


                    ┌──────────┐
                    │ Guardian │  FAIL (max 2 retries)
                    └────┬─────┘
                         │
                         ▼
                    ┌──────────┐     ┌──────────┐     ┌──────────┐
                    │  Coder   │ ──► │  Tester  │ ──► │ Guardian │
                    │(with fix │     │ (post)   │     │ (re-scan)│
                    │ instruc.)│     └──────────┘     └──────────┘
                    └──────────┘
```

---

## 6. Workflow Trace — Real Example

**Scenario**: You type `/orchestrate deliver EPMICMPAT-42` (Add LRU eviction to cache layer)

```
YOU: /orchestrate deliver EPMICMPAT-42

ORCHESTRATOR:
  1. Creates state dir: .agents/state/run-20260507-EPMICMPAT-42/
  2. Calls Analyst agent

ANALYST:
  - Connects to Jira via MCP → fetches EPMICMPAT-42
  - Transitions ticket to "In Analysis"
  - AC is clear → skips interview
  - Classifies: complexity=medium, pipeline_type=feature
  - Writes: requirement.json
  - Returns: "STATUS: pass. complexity=medium pipeline_type=feature"

ORCHESTRATOR:
  3. Selects FEATURE workflow (medium complexity)
  4. Calls Scout agent

SCOUT:
  - Reads requirement.json → knows it's about LRU in cache-node-service
  - Grep: "LruEviction" → finds CacheStore.java, EvictionPolicy.java
  - Reads 6 files, maps methods, finds test patterns
  - Writes: context_snapshot.json
  - Returns: "STATUS: pass. 6 files mapped, 1 module affected"

ORCHESTRATOR:
  5. Calls Planner

PLANNER:
  - Reads requirement.json + context_snapshot.json
  - Creates 5-task DAG:
    task-1: tester writes LruEvictionTest (pre_coding)
    task-2: coder implements EvictionPolicy interface
    task-3: coder implements LruEvictionStrategy
    task-4: coder wires into CacheStore
    task-5: tester adds edge case tests (post_coding)
  - Writes: plan.json + api_contract.json

ORCHESTRATOR:
  6. Calls Reviewer → validates plan → APPROVE
  7. Shows plan to YOU

YOU: "Approve" ← GATE-1

ORCHESTRATOR:
  8. [Parallel] Publishes plan to Confluence + Tester writes failing tests
  9. Calls Coder → implements LRU, runs tests, all pass
  10. Calls Tester (post) → adds edge cases, 87% coverage
  11. Calls Guardian → SonarQube GREEN, 0 blocking issues
  12. Shows quality results to YOU

YOU: "Approve" ← GATE-2

ORCHESTRATOR:
  13. Calls Pipeline-Ops → commits, pushes, triggers Jenkins
  14. Monitors build → SUCCESS (build #147)
  15. Shows build result to YOU

YOU: "Approve" ← GATE-3

ORCHESTRATOR:
  16. Calls Pipeline-Ops → creates MR !89 on GitLab
  17. Updates Jira to "In Review"
  18. Done! "MR !89 created at https://githyd.epam.com/..."
```

---

## 7. Human Approval Gates

### How They Work Technically

```
┌─────────────────────────────────────────────────────────┐
│                  GATE EXECUTION                          │
│                                                         │
│  1. Orchestrator reads state files                      │
│  2. Formats inline summary (so human sees key info)     │
│  3. Calls AskUserQuestion(options: [Approve, Reject])   │
│  4. ─── EXECUTION PAUSES ───                           │
│  5. Human responds                                      │
│  6a. "Approve" → continue to next stage                │
│  6b. "Reject"  → goto specified stage with feedback    │
└─────────────────────────────────────────────────────────┘
```

### Are gates configurable?

**YES** — in `feature.yaml`, each gate has:
- `on_reject.goto` — which stage to loop back to
- `on_reject.max_retries` — how many times to retry
- `on_reject.pass_feedback` — whether human feedback is forwarded
- `show` — which artifacts to display
- `show_section` — which section of the artifact to highlight

### How state survives between gates

All state is persisted as **JSON files on disk** in the state directory. When execution resumes after approval, the next agent simply reads those files. Nothing is lost.

### How humans override AI decisions

- **Reject with feedback** at any gate → AI re-does the work using your feedback
- **Cancel** at GATE-3 → workflow stops, no MR created
- You can also directly edit state files between gates (advanced)

---

## 8. State and Memory

### Run State (Temporary — per workflow run)

```
.agents/state/run-20260507-EPMICMPAT-42/
├── requirement.json          ← Analyst produces
├── context_snapshot.json     ← Scout produces
├── plan.json                 ← Planner produces
├── api_contract.json         ← Planner produces
├── review.json               ← Reviewer produces
├── test_report.json          ← Tester produces
├── changes.json              ← Coder produces
├── quality_report.json       ← Guardian produces
├── pipeline_status.json      ← Pipeline-Ops produces
└── interview_log.md          ← Analyst produces (if interview happened)
```

**This is FILE-BASED state** — not vector DB, not prompt-based. Simple JSON files that agents read/write.

### Agent Memory (Permanent — cross-run learning)

```
.claude/agent-memory/guardian/
├── MEMORY.md                                    ← Index of lessons learned
└── project_release-v3-gate-failure.md           ← Specific incident memory
```

When an agent encounters a notable situation (e.g., a quality gate failure pattern), it writes a memory file. Future runs can reference this to avoid repeating mistakes.

### How agents "remember" within a run

They DON'T have persistent memory within a conversation. Each agent call is a **fresh session**. They "remember" by:
1. Reading state files from disk (primary mechanism)
2. Receiving context in their prompt from the orchestrator
3. The orchestrator tracks which stage it's on

---

## 9. Token Optimization

### Problem: AI models have limited context windows (~200K tokens). A full codebase read would blow the budget.

### Solutions implemented:

| Technique | How It Saves Tokens |
|-----------|-------------------|
| **Scout as single reader** | ONE agent reads codebase, produces compact summary for all others |
| **context_snapshot.json** | ~2KB summary replaces reading 50+ source files |
| **Targeted Maven commands** | Agents only test affected modules, not whole project |
| **Max file read limits** | Scout: max 8 files. Coder: max 3 Scout calls |
| **Haiku model for Scout** | Cheap model for simple search tasks |
| **Sonnet for complex agents** | Expensive model only where reasoning needed |
| **Scoped quality scans** | Guardian checks ONLY files in changes.json |
| **api_contract.json** | Exact signatures prevent coder from exploring to discover them |
| **Startup Protocol** | Agents read files in priority order — stop if enough context |
| **"NEVER bare mvn test"** | Prevents running all tests (slow + noisy output fills context) |

### Context flow efficiency:

```
WITHOUT optimization:
  Each agent reads 50 files × 7 agents = 350 file reads = ~500K tokens ❌

WITH optimization:
  Scout reads 8 files → produces 2KB snapshot → 6 agents read snapshot
  Total: 8 + 6 file reads = ~15K tokens ✅
```

---

## 10. MCP Tools

MCP = **Model Context Protocol** — a standard way for AI to call external APIs.

### How it works:

```
Agent prompt says:     "Fetch Jira issue EPMICMPAT-42"
Agent calls tool:      mcp__jira__jira_get_issue({issue_id: "EPMICMPAT-42"})
MCP server:            jira-mcp.mjs → HTTP GET https://jiraeu.epam.com/rest/api/2/issue/EPMICMPAT-42
Returns:               {title, description, acceptance_criteria, status, ...}
Agent uses result:     Populates requirement.json
```

### Available MCP servers:

| Server | Tools Available |
|--------|----------------|
| **Jira** | get_issue, transition, add_comment, search, create_issue |
| **Jenkins** | get_build_info, trigger_build, get_console_output |
| **GitLab** | create_mr, get_diff, list_branches, get_file |
| **SonarQube** | get_metrics, quality_gate, get_issues |
| **Confluence** | create_page, update_page, search_pages |
| **Azure** | list_vms, get_vm_status |

### How agents get tool access:

In each agent's `.md` frontmatter:
```yaml
tools: Read, Write, mcp__jira__jira_get_issue, mcp__jira__jira_transition_issue
```

Only listed tools are available — agents can't access tools outside their permission set.

---

## 11. Problems Found & Improvements

### ✅ What's Working Well

1. **File-based state** — Simple, debuggable, survives crashes
2. **Scout pattern** — Excellent token optimization
3. **TDD ordering** — Tests before code ensures quality
4. **3 human gates** — Right balance of control vs. automation
5. **Retry logic** — Graceful failure handling with max retries
6. **Parallel execution** — kb_publish ∥ tdd_tests saves time

### ⚠️ Problems Found

| Issue | Severity | Detail |
|-------|----------|--------|
| **Orchestrator is too big** | Medium | `orchestrate.md` is 856 lines — contains ALL workflow logic inline instead of referencing `feature.yaml` |
| **feature.yaml isn't executed directly** | High | The YAML is a *documentation artifact* — the actual execution logic lives in `orchestrate.md`. The YAML and `.md` can drift apart |
| **Scout called redundantly** | Low | Planner and Coder both have `can_call: [scout]` even when `context_snapshot.json` has everything |
| **No workflow engine** | Medium | There's no actual YAML parser/executor — orchestrator.md is a mega-prompt that the AI interprets |
| **Memory is underutilized** | Low | Only guardian has memory entries; other agents don't persist learnings |
| **Hooks hardcode paths** | Low | `log-file-changes.ps1` has a different user's path hardcoded |
| **Token waste on retries** | Medium | Full agent re-invocation on retry (re-reads all state files) |
| **No state checksums** | Low | No way to detect if a state file was corrupted between stages |

### 💡 Suggested Improvements

1. **Make YAML the single source of truth** — build a workflow executor that reads `feature.yaml` and dispatches agents accordingly, eliminating duplication with `orchestrate.md`
2. **Add agent memory to all agents** — coder should remember common patterns, tester should remember flaky test areas
3. **Add state versioning** — each stage writes a version number; if interrupted, resume from last completed stage
4. **Reduce orchestrator prompt size** — split into per-workflow `.md` files that the orchestrator includes dynamically
5. **Add dry-run mode** — show what WOULD happen without executing (useful for demos)
6. **Fix hardcoded paths in hooks**
7. **Add inter-stage validation** — check that expected output files exist before starting next stage

---

## 12. Glossary

| Term | Meaning |
|------|---------|
| **Agent** | An AI persona with specific tools and responsibilities |
| **Subagent** | An agent called by another agent (e.g., Scout called by Coder) |
| **Workflow** | A sequence of stages that deliver a complete piece of work |
| **Stage** | One step in a workflow, executed by one agent |
| **Gate** | A human approval checkpoint that pauses execution |
| **State directory** | Folder holding all JSON artifacts for one workflow run |
| **MCP** | Protocol for AI to call external APIs (Jira, Jenkins, etc.) |
| **Skill** | A reusable step-by-step procedure an agent can follow |
| **DAG** | Directed Acyclic Graph — task dependency ordering |
| **TDD** | Test-Driven Development — write tests first, then code |
| **Context snapshot** | Compact codebase summary that replaces reading all files |
| **Orchestrator** | The coordinator that picks workflows and calls agents in order |
| **api_contract.json** | Exact method signatures so coder doesn't guess |
| **Quorum** | Majority agreement (used in the cache system being built) |

---

## 13. Interview-Ready Summary

### One-liner:
> "We built an AI-powered SDLC system where specialized agents (analyst, planner, coder, tester, quality) deliver Jira stories end-to-end with 3 human approval checkpoints, using file-based state passing and MCP integrations."

### Key talking points:

1. **Multi-agent architecture** — 9 specialist agents with single responsibilities
2. **Token optimization** — Scout agent reads codebase once, produces compact context for all others
3. **TDD-first** — Tests written before code, ensuring quality by design
4. **Human-in-the-loop** — 3 gates prevent AI from making unchecked mistakes
5. **File-based state** — JSON artifacts passed between agents (simple, debuggable, crash-safe)
6. **MCP integration** — AI natively talks to Jira, Jenkins, GitLab, SonarQube
7. **Retry/rollback** — Failed stages loop back with feedback (configurable max retries)
8. **Workflow selection** — Orchestrator auto-selects workflow based on complexity classification

### If asked "How is this different from just using ChatGPT?":
> "ChatGPT is one brain doing everything. Our system is a team of specialized brains — each with limited tools, limited scope, and mandatory human checkpoints. The orchestrator ensures they work in the right order and share results efficiently through state files, not by re-reading the entire codebase."

---

## Appendix: Complete Workflow Execution Diagram

```
Human types: /orchestrate deliver EPMICMPAT-42
                    │
                    ▼
         ┌──────────────────┐
         │   ORCHESTRATOR    │
         │ (orchestrate.md)  │
         └────────┬──────────┘
                  │
      ┌───────────▼───────────┐
      │  1. ANALYST            │  → requirement.json
      │  (Jira fetch + classify)│     complexity = medium
      └───────────┬────────────┘     → selects FEATURE workflow
                  │
      ┌───────────▼───────────┐
      │  2. SCOUT              │  → context_snapshot.json
      │  (codebase mapping)    │     (8 files → 2KB summary)
      └───────────┬────────────┘
                  │
      ┌───────────▼───────────┐
      │  3. PLANNER            │  → plan.json + api_contract.json
      │  (task DAG + TDD order)│     (5 tasks, effort estimates)
      └───────────┬────────────┘
                  │
      ┌───────────▼───────────┐
      │  4. REVIEWER           │  → review.json (APPROVE)
      │  (validate plan)       │
      └───────────┬────────────┘
                  │
      ╔═══════════▼═══════════╗
      ║  5. GATE-1 (HUMAN)    ║  ← YOU approve the plan
      ╚═══════════╤═══════════╝
                  │
         ┌────────┴────────┐         (PARALLEL)
         │                 │
   ┌─────▼─────┐    ┌─────▼─────┐
   │ 6a. KB     │    │ 6b. TESTER│  → test_report.json
   │ PUBLISH    │    │ (TDD pre) │     (failing tests)
   └─────┬──────┘    └─────┬─────┘
         │                 │
         └────────┬────────┘
                  │
      ┌───────────▼───────────┐
      │  7. CODER              │  → changes.json
      │  (implement to pass    │     (files modified)
      │   failing tests)       │
      └───────────┬────────────┘
                  │
      ┌───────────▼───────────┐
      │  8. TESTER (post)      │  → test_report.json (updated)
      │  (edge cases, coverage)│     (≥80% coverage)
      └───────────┬────────────┘
                  │
      ┌───────────▼───────────┐
      │  9. GUARDIAN           │  → quality_report.json
      │  (SonarQube + security)│     (PASS/FAIL)
      └───────────┬────────────┘
                  │                    ┌──── on FAIL: retry
      ╔═══════════▼═══════════╗       │     coder → tester → guardian
      ║ 10. GATE-2 (HUMAN)    ║ ◄────┘     (max 2 retries)
      ╚═══════════╤═══════════╝
                  │
      ┌───────────▼───────────┐
      │ 11. PIPELINE-OPS       │  → pipeline_status.json
      │  (commit, push, build) │     (build #147 SUCCESS)
      └───────────┬────────────┘
                  │
      ╔═══════════▼═══════════╗
      ║ 12. GATE-3 (HUMAN)    ║  ← YOU approve MR creation
      ╚═══════════╤═══════════╝
                  │
      ┌───────────▼───────────┐
      │ 13. RAISE MR           │  → MR !89 on GitLab
      │  (GitLab MR + Jira)   │     Jira → "In Review"
      └───────────────────────┘

                  🎉 DONE!
```

---

*Generated on 2026-05-07. Source: `.claude/` folder analysis of EdgeFabric Atlas project.*

