# AI-Driven SDLC Orchestration — Complete Internship Guide

> **Audience**: Interns, new joiners, demo presenters, interview candidates.
> **Project**: EdgeFabric Atlas — a distributed caching system on Azure.
> **Created**: 2026-05-08 — based on deep analysis of the `.claude/` folder.

---

## Table of Contents

1. [What Is This System?](#1-what-is-this-system)
2. [Agents & Subagents](#2-agents--subagents)
3. [Context Window Optimization](#3-context-window-optimization)
4. [MCP, Skills & Commands](#4-mcp-skills--commands)
5. [feature.yaml Deep Walkthrough](#5-featureyaml-deep-walkthrough)
6. [DAG Execution & Parallel Processing](#6-dag-execution--parallel-processing)
7. [Human Approval Gates](#7-human-approval-gates)
8. [Retry & Failure Handling](#8-retry--failure-handling)
9. [Memory & State Management](#9-memory--state-management)
10. [Full Workflow Trace — "Add JWT Authentication"](#10-full-workflow-trace)
11. [System Validation — Problems Found](#11-system-validation--problems-found)
12. [Suggested Improvements](#12-suggested-improvements)
13. [Interview & Presentation Cheat Sheet](#13-interview--presentation-cheat-sheet)
14. [Beginner-Friendly Glossary](#14-beginner-friendly-glossary)

---

## 1. What Is This System?

Imagine you have a **full software team** — but every member is an AI agent.

You give it a Jira ticket. It reads the ticket, asks you clarification questions, plans the work, writes tests first (TDD!), writes code, checks quality, builds, and raises a merge request. You only need to approve at 3 checkpoints.

```
YOU: "Deliver EPMICMPAT-42"
                │
    ┌───────────▼────────────┐
    │   AI AGENT TEAM         │
    │                         │
    │  Analyst → Scout →      │
    │  Planner → Reviewer →   │
    │  Tester → Coder →       │
    │  Guardian → Pipeline    │
    └───────────┬─────────────┘
                │
    MR !89 ready for review ✅
```

### Real-World Analogy

Think of ordering food at a restaurant:

| Restaurant           | AI System           | What They Do                          |
|----------------------|----------------------|---------------------------------------|
| Waiter               | **Analyst**          | Takes your order (reads Jira ticket)  |
| Kitchen Scout        | **Scout**            | Checks what ingredients are available |
| Head Chef            | **Planner**          | Plans the recipe (task breakdown)     |
| Sous Chef            | **Architect**        | Decides cooking technique for complex dishes |
| Food Critic          | **Reviewer**         | Checks if recipe looks right          |
| Line Cook            | **Coder**            | Actually cooks the food (writes code) |
| Taste Tester         | **Tester**           | Tests the food before AND after cooking |
| Health Inspector      | **Guardian**         | Checks food safety (SonarQube)       |
| Delivery Driver      | **Pipeline-Ops**     | Packages and delivers (CI/CD + MR)   |
| Restaurant Manager   | **Orchestrator**     | Coordinates everyone                  |

**You (the customer)** only approve at 3 points:
1. "Is this the right recipe?" (plan approval)
2. "Does it pass health inspection?" (quality approval)
3. "Ship it?" (MR approval)

---

## 2. Agents & Subagents

### 2.1 What Are Agents?

An agent is a **job description for an AI**. Each `.md` file in `.claude/agents/` defines:
- **Who** it is (name, persona)
- **What tools** it can use (Jira, Git, SonarQube, etc.)
- **What model** powers it (sonnet = smart, haiku = cheap/fast, opus = most powerful)
- **What rules** it must follow

**Agents don't hold memory between calls.** Each invocation is a fresh session. They "remember" by reading JSON files from the state directory.

```
.claude/agents/
├── analyst.md       ← Entry point — fetches Jira, classifies complexity
├── scout.md         ← Read-only codebase explorer (CHEAP model)
├── planner.md       ← Breaks work into task DAG
├── architect.md     ← Design decisions for complex features
├── reviewer.md      ← Validates plans, publishes to Confluence
├── coder.md         ← Writes production Java code
├── tester.md        ← Writes tests (before AND after code)
├── guardian.md      ← Quality gate (SonarQube, security, coverage)
├── pipeline-ops.md  ← Git commit, Jenkins build, GitLab MR
└── release-pilot.md ← Release branch management
```

### 2.2 Agent Details

| Agent | Model | Tools | Produces | Consumes |
|-------|-------|-------|----------|----------|
| **Analyst** | sonnet | Jira, Confluence, AskUser | `requirement.json`, `interview_log.md` | User input / Jira ticket |
| **Scout** | haiku (cheap!) | Read, Grep, Glob, Bash | `context_snapshot.json`, `context_map.json` | `requirement.json` |
| **Planner** | opus | Read, Write, Grep, Glob, Agent | `plan.json`, `api_contract.json` | `requirement.json`, `context_snapshot.json` |
| **Architect** | opus | Read, Write, Grep, Confluence | `architecture.json` | `requirement.json`, `context_map.json` |
| **Reviewer** | sonnet | Read, Write, Jira, Confluence | `review.json`, KB page | `requirement.json`, `plan.json` |
| **Tester** | sonnet | Read, Write, Bash, Agent | `test_report.json`, test files | `plan.json`, `api_contract.json`, `context_snapshot.json` |
| **Coder** | sonnet | Read, Edit, Write, Bash, Agent | `changes.json`, source files | `plan.json`, `api_contract.json`, `context_snapshot.json`, `test_report.json` |
| **Guardian** | opus | Read, Bash, Write, SonarQube | `quality_report.json` | `changes.json`, `test_report.json` |
| **Pipeline-Ops** | sonnet | Bash, Write, Jenkins, GitLab, Jira | `pipeline_status.json`, MR | `changes.json`, `requirement.json` |

### 2.3 What Are Subagents?

A subagent is an agent called **by another agent** during execution. The primary subagent is **Scout**.

```
Coder is implementing LRU eviction
  → Coder needs to know CacheStore's API
  → Coder calls Scout (subagent)
    → Scout greps for CacheStore, reads 2 files
    → Scout returns: "CacheStore has get(), put(), evict() methods"
  → Coder uses that info to write code
```

**Why subagents exist:**
1. **Token savings** — Instead of the Coder scanning the entire repo (500K tokens), Scout does a targeted search (5K tokens)
2. **Task isolation** — Scout is read-only, can't accidentally modify code
3. **Specialization** — Scout uses haiku (cheap model), Coder uses sonnet (smart model)
4. **Reusability** — Any agent can call Scout, not just Coder

### 2.4 How Agents Communicate

Agents do NOT talk to each other directly. They communicate through **files on disk**:

```
┌──────────┐  requirement.json   ┌──────────┐  context_snapshot.json  ┌──────────┐
│ Analyst   │ ─────────────────► │  Scout    │ ──────────────────────► │ Planner  │
└──────────┘                     └──────────┘                         └────┬─────┘
                                                                          │
                                                              plan.json + api_contract.json
                                                                          │
                                                    ┌─────────────────────┼───────────────┐
                                                    ▼                     ▼               ▼
                                              ┌──────────┐        ┌──────────┐     ┌──────────┐
                                              │ Reviewer  │        │  Tester   │     │  Coder   │
                                              └──────────┘        └──────────┘     └──────────┘
```

**Key insight**: The orchestrator calls each agent one at a time (or in parallel groups). The output of one agent becomes the input for the next. Everything is saved as JSON in the state directory.

### 2.5 Are Agents Stateless or Stateful?

**Stateless within sessions** — each agent call is a fresh AI session with no memory of previous calls.

**Stateful across sessions via files** — agents read JSON artifacts from the state directory that previous agents wrote. This is the "memory" mechanism.

### 2.6 Is the Orchestrator Doing All the Work?

**Partially yes — this is a known issue.** The orchestrator (`commands/orchestrate.md`) is an 856-line mega-prompt that contains ALL workflow logic inline. It doesn't actually parse `feature.yaml` — it has the logic hardcoded. This means:

- The YAML and the orchestrator can drift apart
- The orchestrator prompt is very large (wastes tokens)
- There's no real workflow engine — the AI interprets the mega-prompt

However, it DOES properly delegate to subagents via `Agent(subagent_type="coder")` calls. Each specialist agent runs in its own session with its own tools.

---

## 3. Context Window Optimization

### 3.1 The Problem

AI models have a limited context window (~200K tokens). A full Java codebase could be 500K+ tokens. If every agent read the entire repo, you'd blow the token budget instantly.

### 3.2 The Solution: Scout + context_snapshot.json

```
WITHOUT optimization:                    WITH optimization:
─────────────────────                    ────────────────────
Analyst reads 50 files     (100K)        Analyst reads Jira        (2K)
Scout reads 50 files       (100K)        Scout reads 8 files       (15K)
Planner reads 50 files     (100K)          → writes context_snapshot.json (2K)
Coder reads 50 files       (100K)        Planner reads snapshot    (2K)
Tester reads 50 files      (100K)        Coder reads snapshot      (2K)
Guardian reads 50 files    (100K)        Tester reads snapshot     (2K)
────────────────────────────             Guardian reads snapshot   (2K)
TOTAL: ~600K tokens ❌                   ────────────────────────────
                                         TOTAL: ~27K tokens ✅
```

### 3.3 What Is context_snapshot.json?

Scout reads the codebase ONCE and produces a compact JSON summary:

```json
{
  "affected_modules": [
    { "artifact_id": "cache-node-service", "maven_module_path": "cache-node-service", ... }
  ],
  "key_files": [
    { "path": "src/.../CacheServiceImpl.java", "role": "main cache logic",
      "public_methods": ["get()", "put()", "evict()"],
      "checked_exceptions": ["CacheFullException"] }
  ],
  "class_hierarchy": {
    "CacheServiceImpl": { "implements": ["CacheService"], "key_dependencies": ["CacheStore"] }
  },
  "test_patterns": {
    "imports_template": ["org.junit.jupiter.api.Test", "org.mockito.Mock", ...],
    "assertion_library": "AssertJ",
    "test_class_naming": "{ClassName}Test"
  },
  "maven_test_commands": {
    "module_only": "mvn test -pl cache-node-service -am"
  }
}
```

**Every downstream agent reads this 2KB file instead of scanning 50+ source files.**

### 3.4 What Is api_contract.json?

The Planner produces exact method signatures so the Coder doesn't have to explore the codebase to figure out what to implement:

```json
{
  "interfaces_to_implement": [
    {
      "task_id": "task-003",
      "fqcn": "com.epam.edgefabric.cache.eviction.LruEvictionStrategy",
      "methods": [
        { "signature": "void evict(String key)", "return_type": "void", "throws": [] }
      ]
    }
  ]
}
```

### 3.5 Five Types of Memory in This System

| Type | Location | What It Stores | Lifespan |
|------|----------|---------------|----------|
| **File memory** (primary) | `.agents/state/run-YYYYMMDD-{issue}/` | JSON artifacts between stages | Per workflow run |
| **Snapshot memory** | `context_snapshot.json` | Compact codebase summary | Per workflow run |
| **Agent memory** | `.claude/agent-memory/{agent}/` | Lessons learned across runs | Permanent |
| **Hook memory** | `.claude/hooks/change-log.txt` | Every file change timestamped | Permanent |
| **Workflow memory** | `feature.yaml` stages | What stage we're on, what failed | Per run (in orchestrator) |

**There is NO vector memory or embedding-based retrieval.** Everything is file-based JSON. Simple, debuggable, crash-safe.

### 3.6 Other Token-Saving Techniques

| Technique | How It Saves Tokens |
|-----------|-------------------|
| Scout uses haiku model | Cheapest model for simple grep/read tasks |
| Max 8 files per Scout call | Hard limit prevents over-reading |
| Coder max 3 Scout calls | Prevents exploration spirals |
| Scoped Maven commands | `mvn test -pl module -am` not `mvn test` (whole project) |
| Agents return ≤3 sentences | Long outputs go to JSON files, not response text |
| Startup Protocol | Agents read artifacts in priority order — stop when enough context |
| "NEVER bare mvn test" | Prevents flooding context with 10K lines of test output |

---

## 4. MCP, Skills & Commands

### 4.1 MCP (Model Context Protocol)

MCP is a **bridge** between AI agents and external systems. Without MCP, agents can't talk to Jira, Jenkins, or GitLab.

```
Agent says:        "Fetch Jira issue EPMICMPAT-42"
                          │
Agent calls tool:  mcp__jira__jira_get_issue({issue_id: "EPMICMPAT-42"})
                          │
MCP server:        jira-mcp.mjs → HTTP GET https://jiraeu.epam.com/rest/api/2/issue/EPMICMPAT-42
                          │
Returns:           {title, description, acceptance_criteria, status, ...}
                          │
Agent uses result: Populates requirement.json
```

**How MCP differs from normal prompts:** Normal prompts are just text. MCP gives agents the ability to **take real actions** — create Jira tickets, trigger Jenkins builds, raise GitLab MRs. Each agent only has access to the MCP tools listed in its frontmatter (permission control).

### Available MCP Servers

| Server | What Agents Can Do With It |
|--------|---------------------------|
| **Jira** | Get issues, transition status, add comments, search, create issues |
| **Jenkins** | Trigger builds, get build info, get console logs, check queue |
| **GitLab** | Create MRs, get diffs, list branches, read files |
| **SonarQube** | Get metrics, quality gate status, get issues/hotspots |
| **Confluence** | Create/update pages, search knowledge base |
| **Azure** | List VMs, check VM status |

### Agent Tool Permissions

Each agent ONLY sees the tools declared in its frontmatter. For example:

```yaml
# analyst.md frontmatter
tools: Read, Write, AskUserQuestion, mcp__jira__jira_get_issue, mcp__jira__jira_transition_issue, ...

# scout.md frontmatter
tools: Read, Grep, Glob, Bash   ← NO MCP tools! Scout is read-only.

# guardian.md frontmatter
tools: Read, Bash, Write, mcp__sonarqube__sonar_get_metrics, ...   ← Only SonarQube MCP
```

### 4.2 Skills

Skills are **reusable step-by-step recipes** that agents follow. Think of them as SOPs (Standard Operating Procedures).

```
.claude/skills/
├── SKILLS_REGISTRY.md           ← Index of all skills
├── maven-test-runner/SKILL.md   ← How to run Maven tests properly
├── jenkins-branch-status/       ← How to check Jenkins build status
├── sonarqube-gate-summary/      ← How to check SonarQube quality gate
├── git-commit-push/             ← How to stage, commit, push safely
├── jira-transition/             ← How to move Jira tickets
├── confluence-publish/          ← How to publish pages to KB
├── pipeline-monitor/            ← How to poll Jenkins every 4 min
└── gitlab-mr-review/            ← How to do pre-merge review
```

**How skills work:** An agent reads the skill's `SKILL.md` and follows its steps using its tools. Like a cook following a recipe card.

```
Guardian agent needs to check SonarQube
  → Guardian reads sonarqube-gate-summary/SKILL.md
  → SKILL.md says: "Step 1: call sonar_quality_gate, Step 2: call sonar_get_metrics, ..."
  → Guardian executes those steps
  → Guardian writes results to quality_report.json
```

**Skills are shared across agents:**

| Skill | Used By |
|-------|---------|
| `jira-transition` | analyst, pipeline-ops, reviewer |
| `maven-test-runner` | tester, coder |
| `git-commit-push` | pipeline-ops |
| `sonarqube-gate-summary` | guardian |
| `confluence-publish` | reviewer |
| `pipeline-monitor` | pipeline-ops |

**Why skills exist:**
1. **Consistency** — Every agent runs Maven tests the same way
2. **Reusability** — Write the recipe once, use it everywhere
3. **Maintainability** — Update one SKILL.md, all agents benefit

### 4.3 Commands

Commands are **entry points** — what the human types to trigger workflows:

```
.claude/commands/
├── orchestrate.md   ← THE main entry point (856 lines!)
├── code.md          ← Direct coding tasks
├── quality.md       ← Quality checks
├── devops.md        ← Pipeline operations
├── story.md         ← Jira story operations
├── bugfix.md        ← Quick bug fix
├── hotfix.md        ← Production emergency
├── spike.md         ← Research/investigation
└── release.md       ← Release management
```

**How commands trigger workflows:**

```
User types: /orchestrate deliver EPMICMPAT-42
                    │
                    ▼
     orchestrate.md parses request
                    │
                    ▼
     Calls Analyst → gets complexity = "medium"
                    │
                    ▼
     Selects FEATURE workflow
                    │
                    ▼
     Executes stages: scout → planner → reviewer → GATE → tester → coder → ...
```

---

## 5. feature.yaml Deep Walkthrough

The file `.claude/agents/workflows/feature.yaml` defines the FEATURE workflow — the standard path for medium-complexity work. It has **13 stages**.

### Stage-by-Stage Breakdown

```
┌─────────────────────────────────────────────────────────────┐
│                    FEATURE WORKFLOW                           │
│                                                              │
│  1. requirements  ──► 2. context_scout  ──► 3. planning     │
│       (analyst)          (scout)              (planner)      │
│                                                              │
│  ──► 4. review_plan  ──► 5. human_gate_1  ──►               │
│       (reviewer)          (YOU approve)                      │
│                                                              │
│  ──► 6a. kb_publish  ┐                                      │
│       (reviewer)      ├── PARALLEL ──►                      │
│  ──► 6b. tdd_tests   ┘                                      │
│       (tester)                                               │
│                                                              │
│  ──► 7. implementation ──► 8. coverage_tests                │
│       (coder)               (tester)                         │
│                                                              │
│  ──► 9. quality ──► 10. human_gate_2  ──►                   │
│       (guardian)      (YOU approve)                          │
│                                                              │
│  ──► 11. pipeline ──► 12. human_gate_3 ──► 13. raise_mr    │
│       (pipeline-ops)   (YOU approve)        (pipeline-ops)  │
└─────────────────────────────────────────────────────────────┘
```

### Every Stage Explained

#### Stage 1: `requirements` (Analyst)
- **Fetches** Jira ticket via MCP
- **Interviews** you if acceptance criteria are unclear (max 3 rounds × 3 questions)
- **Classifies** complexity (simple/medium/complex) and type (feature/bugfix/hotfix)
- **Produces**: `requirement.json`
- **Jira update**: moves ticket to "In Analysis"

#### Stage 2: `context_scout` (Scout)
- **Reads** `requirement.json` to know what's needed
- **Searches** codebase with Grep/Glob (max 8 files)
- **Maps** public methods, constructors, exceptions, test patterns
- **Produces**: `context_snapshot.json` — the compact codebase summary ALL downstream agents reuse
- **Uses haiku model** — cheap and fast

#### Stage 3: `planning` (Planner)
- **Reads** `requirement.json` + `context_snapshot.json`
- **Decomposes** feature into atomic tasks as a DAG
- **TDD ordering**: test tasks come BEFORE their implementation tasks
- **Assigns** each task to tester or coder
- **Estimates** effort (small/medium/large)
- **Produces**: `plan.json` + `api_contract.json`
- Can call Scout once if `context_snapshot.json` is missing info

#### Stage 4: `review_plan` (Reviewer)
- **Validates**: all ACs covered? Valid DAG? No task > 100 LOC?
- **Produces**: `review.json` (APPROVE or REJECT_WITH_FEEDBACK)
- **On reject**: loops back to planner (max 1 retry)

#### Stage 5: `human_gate_1` (YOU)
- **Shows** you: plan summary, tasks, risks, reviewer verdict
- **Approve**: continues to implementation
- **Reject with feedback**: loops back to analyst (max 2 retries)

#### Stage 6a + 6b: PARALLEL (kb_publish + tdd_tests)
- **kb_publish** (Reviewer): publishes plan to Confluence, updates Jira to "Ready for Dev"
- **tdd_tests** (Tester): writes FAILING tests from acceptance criteria
- **Run simultaneously** because they don't depend on each other
- Tester uses `api_contract.json` for exact method signatures — no guessing!

#### Stage 7: `implementation` (Coder)
- **Reads** failing tests + `api_contract.json`
- **Writes MINIMUM code** to make tests pass (TDD!)
- **Never modifies test files**
- **Runs tests** after each change
- **Produces**: `changes.json` (list of modified files)
- `depends_on: [kb_publish, tdd_tests]` — waits for both parallel tasks

#### Stage 8: `coverage_tests` (Tester, post_coding mode)
- **Adds** edge case tests, boundary tests, regression tests
- **Targets** ≥80% coverage on new code
- **Updates**: `test_report.json`

#### Stage 9: `quality` (Guardian)
- **Runs** SonarQube analysis, linting, security scan
- **Checks** coverage meets 80% threshold
- **Scoped** to only files in `changes.json` (not whole project)
- **On FAIL**: sends coder back to fix (max 2 retries)
- **Produces**: `quality_report.json`

#### Stage 10: `human_gate_2` (YOU)
- **Shows**: quality gate results, changed files, test coverage
- **Approve**: triggers pipeline
- **Reject**: sends back to coder (max 1 retry)

#### Stage 11: `pipeline` (Pipeline-Ops)
- **Commits** only files from `changes.json`
- **Pushes** to feature branch
- **Triggers** Jenkins build
- **Monitors** build (polls every 4 min, max 60 min)
- **Produces**: `pipeline_status.json`
- **On FAILURE**: produces `pipeline_failure.json`, retries once

#### Stage 12: `human_gate_3` (YOU)
- **Shows**: build number, status, branch name
- **Approve**: creates MR
- **Cancel**: stops workflow

#### Stage 13: `raise_mr` (Pipeline-Ops)
- **Creates** merge request on GitLab
- **Includes**: AC checklist, files changed, test results, quality gate status
- **Updates** Jira to "In Review"

### Conditional Branching

```yaml
on_reject:
  goto: planning        # Which stage to go back to
  max_retries: 1        # How many times to retry
  pass_artifact: review.json  # What feedback to pass
```

Each stage can define what happens on failure:
- `review_plan` → goes back to `planning` (max 1 retry)
- `human_gate_1` → goes back to `requirements` (max 2 retries)
- `quality` → goes back to `implementation` (max 2 retries)
- `pipeline` → retries itself (max 1 retry)

---

## 6. DAG Execution & Parallel Processing

### 6.1 What Is a DAG?

DAG = **Directed Acyclic Graph**. It means tasks have dependencies but no circular loops.

```
Simple sequential:    A → B → C → D

DAG with parallelism:
        A
       / \
      B   C     ← B and C run in parallel (no dependency on each other)
       \ /
        D       ← D waits for BOTH B and C
```

### 6.2 Why DAG?

1. **Parallel execution** — independent tasks run simultaneously, saving time
2. **Dependency tracking** — ensures tasks run in correct order
3. **TDD ordering** — test tasks MUST come before their implementation tasks

### 6.3 Parallel Execution in feature.yaml

The workflow has ONE explicit parallel group:

```yaml
- id: kb_publish
  parallel_group: post_gate1    ← Same group!

- id: tdd_tests
  parallel_group: post_gate1    ← Same group!
```

**Why these two run in parallel:**
- `kb_publish` publishes the plan to Confluence — no code changes
- `tdd_tests` writes failing tests — no dependency on Confluence
- Neither needs the other's output
- Running them together saves 5-10 minutes

```
SEQUENTIAL (wasteful):           PARALLEL (efficient):
─────────────────────            ─────────────────────
GATE-1 approved                  GATE-1 approved
  ↓                                ↓
kb_publish (5 min)              kb_publish ──┐
  ↓                             tdd_tests  ──┤ (5 min total)
tdd_tests (5 min)                            │
  ↓                               ↓──────────┘
coder (10 min)                  coder (10 min)
─────────────────                ──────────────
TOTAL: 20 min                    TOTAL: 15 min
```

### 6.4 Task-Level DAG (Inside plan.json)

The Planner creates a DAG of tasks within `plan.json`:

```
task-001: Write LruEvictionTest          (tester, pre_coding)
    ↓
task-002: Implement EvictionPolicy       (coder)
    ↓
task-003: Write LruEvictionStrategy      (coder)    depends_on: [task-002]
    ↓
task-004: Wire into CacheStore           (coder)    depends_on: [task-003]
    ↓
task-005: Add edge case tests            (tester, post_coding)  depends_on: [task-004]
```

---

## 7. Human Approval Gates

### 7.1 Three Gates

| Gate | When | What You See | Options |
|------|------|-------------|---------|
| **GATE-1** | After plan is ready | Task list, risks, reviewer verdict | Approve / Reject with feedback |
| **GATE-2** | After code + quality check | Quality gate, coverage, changed files | Approve / Reject with feedback |
| **GATE-3** | After pipeline build passes | Build number, status, branch | Approve / Cancel |

### 7.2 How Gates Work Technically

```
┌──────────────────────────────────────────┐
│            GATE EXECUTION                 │
│                                          │
│  1. Orchestrator reads state files       │
│  2. Formats inline summary (key info)    │
│  3. Calls AskUserQuestion               │
│  4. ─── EXECUTION PAUSES ───            │
│  5. Human responds                       │
│  6a. "Approve" → next stage runs        │
│  6b. "Reject"  → goto previous stage    │
│                    with feedback         │
└──────────────────────────────────────────┘
```

### 7.3 What Happens on APPROVE

```
Human says: "Approve"
    │
    ▼
Orchestrator reads state files from disk
    │
    ▼
Next stage begins (e.g., coder reads plan.json + test_report.json)
    │
    ▼
Workflow continues normally
```

State is preserved because everything is on disk. There's nothing in-memory to lose.

### 7.4 What Happens on REJECT

```
Human says: "Reject — the plan doesn't cover error handling for null keys"
    │
    ▼
Orchestrator saves feedback
    │
    ▼
Goes back to configured stage (e.g., GATE-1 → requirements, GATE-2 → implementation)
    │
    ▼
The target agent is re-called WITH the feedback appended to its prompt
    │
    ▼
Agent corrects its work based on feedback
    │
    ▼
Workflow resumes forward
```

**Example rejection flow:**

```
GATE-1 REJECT (max 2 retries):
  "Reject: Missing edge case for cache overflow"
       │
       ▼
  Analyst re-runs with feedback
       │
       ▼
  Scout re-maps → Planner re-plans → Reviewer re-validates
       │
       ▼
  GATE-1 again (attempt 2 of 3)
```

### 7.5 Why Gates Matter in Enterprise

- **Compliance** — Auditors need proof of human review
- **Safety** — AI can make mistakes; humans catch them
- **Control** — You decide when code ships
- **Feedback loop** — Rejections improve the AI's work

### 7.6 Gate Configuration in feature.yaml

```yaml
- id: human_gate_1
  type: human_approval
  show: [review.json]                # What to display
  show_section: "human_summary"      # Which section to highlight
  on_reject:
    goto: requirements               # Where to go back
    max_retries: 2                   # How many retries
    pass_feedback: true              # Forward human's text to agent
```

Gates are fully configurable — you can change which stages to roll back to, how many retries, and what data to show.

---

## 8. Retry & Failure Handling

### 8.1 Retry Points

| Stage | On Failure | Goes Back To | Max Retries |
|-------|-----------|-------------|-------------|
| `review_plan` | Plan rejected | `planning` | 1 |
| `human_gate_1` | Human rejects | `requirements` | 2 |
| `quality` | SonarQube FAIL | `implementation` | 2 |
| `human_gate_2` | Human rejects | `implementation` | 1 |
| `pipeline` | Build fails | `pipeline` (itself) | 1 |

### 8.2 Retry Flow

```
quality stage FAILS (coverage = 72%, threshold = 80%)
    │
    ▼
Guardian writes quality_report.json with fix instructions:
  "File: LruEvictionStrategy.java, line 45: uncovered branch for null key"
    │
    ▼
Coder is re-invoked with quality_report.json appended
    │
    ▼
Coder fixes the uncovered branch
    │
    ▼
Tester runs coverage again
    │
    ▼
Guardian re-scans → coverage = 85% → PASS ✅
```

### 8.3 What Happens When Retries Are Exhausted

**The workflow stops.** The orchestrator reports the failure to the human. Artifacts remain in the state directory for debugging.

```
Retry 1: quality FAIL → coder fix → quality FAIL
Retry 2: quality FAIL → coder fix → quality FAIL
Retries exhausted → "WORKFLOW HALTED: Quality gate failed after 2 retries.
  See .agents/state/run-20260508-EPMICMPAT-42/quality_report.json for details."
```

No automatic escalation or fallback exists beyond the configured retries. The human must intervene manually.

### 8.4 Pipeline Failure Handling

Pipeline failures get special treatment:

```
Jenkins build FAILS
    │
    ▼
pipeline-ops writes pipeline_failure.json:
  { "failure_type": "compilation", "failed_stage": "compile",
    "error_lines": ["CacheService.java:42: cannot find symbol..."] }
    │
    ▼
pipeline-ops invokes jenkins-branch-status skill for diagnosis
    │
    ▼
Jira updated to "Failed Build"
    │
    ▼
Retry: pipeline-ops retries build once
    │
    ▼
If still fails → workflow halts
```

---

## 9. Memory & State Management

### 9.1 Run State (Temporary — per workflow)

Each workflow run creates a directory:

```
.agents/state/run-20260508-EPMICMPAT-42/
├── requirement.json          ← Stage 1: Analyst
├── interview_log.md          ← Stage 1: Analyst (if interview happened)
├── context_snapshot.json     ← Stage 2: Scout
├── plan.json                 ← Stage 3: Planner
├── api_contract.json         ← Stage 3: Planner
├── review.json               ← Stage 4: Reviewer
├── test_report.json          ← Stage 6b: Tester (updated in Stage 8)
├── changes.json              ← Stage 7: Coder
├── quality_report.json       ← Stage 9: Guardian
├── pipeline_status.json      ← Stage 11: Pipeline-Ops
└── pipeline_failure.json     ← Stage 11: Pipeline-Ops (on failure only)
```

**This is the primary communication mechanism.** No databases, no message queues, no vector stores. Just files.

### 9.2 Agent Memory (Permanent — cross-run learning)

```
.claude/agent-memory/
├── guardian/
│   ├── MEMORY.md                                    ← Index of lessons
│   └── project_release-v3-gate-failure.md           ← Specific incident
├── devops-specialist/
│   └── ...
└── tdd-test-architect/
    └── ...
```

When an agent encounters a notable situation (e.g., a recurring SonarQube failure pattern), it can write a memory file. Future runs reference this to avoid repeating mistakes.

**Currently underutilized** — only `guardian`, `devops-specialist`, and `tdd-test-architect` have memory entries. Other agents don't persist learnings.

### 9.3 Hook Memory (Audit Trail)

```
.claude/hooks/change-log.txt
─────────────────────────────
[2026-04-23 12:22:03]  Edit  [cache-node-service]  CacheServiceImpl.java
[2026-04-23 12:43:20]  Edit  [cache-node-service]  CacheServiceImpl.java
[2026-04-23 12:47:52]  Edit  [cache-node-service]  CacheNodeController.java
```

A post-tool-use hook logs every file modification with timestamps. Useful for auditing what the AI changed.

### 9.4 How State Survives Between Gates

All state is **files on disk**. When the workflow pauses at a gate for human approval, nothing is lost. When execution resumes, the next agent simply reads the JSON files.

```
GATE-1 pauses ─── you go for lunch ─── you come back ─── "Approve"
    │                                                         │
    ▼                                                         ▼
State files on disk                                    Coder reads plan.json
(unchanged while you eat)                              from disk → continues
```

---

## 10. Full Workflow Trace

**Scenario**: You type `/orchestrate deliver EPMICMPAT-99` where the story is "Add JWT Authentication to Cache Node API"

### Step-by-Step

```
YOU: /orchestrate deliver EPMICMPAT-99

═══════════════════════════════════════════════════════
STEP 1: ORCHESTRATOR SETUP
═══════════════════════════════════════════════════════
- Creates: .agents/state/run-20260508-EPMICMPAT-99/
- Parses: issue_id = EPMICMPAT-99

═══════════════════════════════════════════════════════
STEP 2: ANALYST
═══════════════════════════════════════════════════════
- Connects to Jira → fetches EPMICMPAT-99
- Title: "Add JWT Authentication to Cache Node API"
- AC: "All cache endpoints require valid JWT token"
- Transitions Jira to "In Analysis"
- AC is clear → skips interview
- Classifies: complexity=medium, pipeline_type=feature
- Writes: requirement.json
- Returns: "STATUS: pass. complexity=medium pipeline_type=feature"

═══════════════════════════════════════════════════════
STEP 3: WORKFLOW SELECTION → FEATURE
═══════════════════════════════════════════════════════

═══════════════════════════════════════════════════════
STEP 4: SCOUT (context_snapshot)
═══════════════════════════════════════════════════════
- Reads requirement.json → needs security/JWT files in cache-node-service
- Grep: "SecurityConfig" → finds nothing (new feature!)
- Grep: "@RestController" → finds CacheNodeController.java
- Reads 6 files: CacheNodeController, CacheService, application.properties,
  SecurityConfig pattern from load-balancer-service, pom.xml, existing test
- Writes context_snapshot.json:
  {
    affected_modules: [{ artifact_id: "cache-node-service", ... }],
    key_files: [
      { path: "CacheNodeController.java", public_methods: ["get", "put", "delete"] },
      { path: "application.properties", role: "config" }
    ],
    test_patterns: { assertion_library: "AssertJ", ... },
    maven_test_commands: { module_only: "mvn test -pl cache-node-service -am" }
  }
- Returns: "STATUS: pass. 6 files mapped, 1 module affected"

═══════════════════════════════════════════════════════
STEP 5: PLANNER
═══════════════════════════════════════════════════════
- Reads requirement.json + context_snapshot.json
- Creates task DAG:
  task-001: tester(pre) — Write JwtAuthFilterTest (failing)
  task-002: tester(pre) — Write SecurityConfigTest (failing)
  task-003: coder — Implement JwtAuthFilter
  task-004: coder — Implement SecurityConfig
  task-005: coder — Add JWT dependencies to pom.xml
  task-006: coder — Add jwt.secret to application.properties
  task-007: tester(post) — Edge case tests (expired token, malformed, etc.)
- Writes plan.json + api_contract.json:
  { interfaces_to_implement: [
      { fqcn: "JwtAuthFilter", methods: [
        { signature: "void doFilterInternal(HttpServletRequest, HttpServletResponse, FilterChain)" }
      ]}
    ]
  }
- Returns: "STATUS: pass. 7 tasks, self_scores=0.8/0.9/0.8"

═══════════════════════════════════════════════════════
STEP 6: REVIEWER
═══════════════════════════════════════════════════════
- Validates: all ACs mapped ✅, TDD order ✅, no task >100 LOC ✅
- Writes review.json: { verdict: "APPROVE", human_summary: "Clean plan, TDD ordered, 7 tasks covering JWT filter + config" }

═══════════════════════════════════════════════════════
STEP 7: GATE-1 (YOU)
═══════════════════════════════════════════════════════
  Story:      EPMICMPAT-99 — Add JWT Authentication
  Complexity: medium | Workflow: feature
  Reviewer:   APPROVE — Clean plan, TDD ordered
  Tasks (7):
    [task-001] JwtAuthFilterTest        | tester | small
    [task-002] SecurityConfigTest       | tester | small
    [task-003] Implement JwtAuthFilter  | coder  | medium
    [task-004] SecurityConfig           | coder  | small
    [task-005] Add JWT deps             | coder  | small
    [task-006] Add config properties    | coder  | small
    [task-007] Edge case tests          | tester | medium

YOU: "Approve" ✅

═══════════════════════════════════════════════════════
STEP 8: PARALLEL — kb_publish + tdd_tests
═══════════════════════════════════════════════════════
  [Thread A] Reviewer → publishes plan to Confluence page
  [Thread B] Tester → writes JwtAuthFilterTest + SecurityConfigTest
             → runs tests → confirms ALL FAIL (feature doesn't exist yet)
             → writes test_report.json

═══════════════════════════════════════════════════════
STEP 9: CODER
═══════════════════════════════════════════════════════
- Reads context_snapshot.json → knows file paths
- Reads api_contract.json → knows exact signatures
- Reads test_report.json → knows which tests to make pass
- Implements:
  - JwtAuthFilter.java (new file)
  - SecurityConfig.java (new file)
  - pom.xml (adds spring-boot-starter-security, jjwt)
  - application.properties (adds jwt.secret, jwt.expiration)
- Runs: mvn test -pl cache-node-service -am → 12/12 tests pass ✅
- Writes changes.json: { files_modified: ["JwtAuthFilter.java", "SecurityConfig.java", "pom.xml", "application.properties"] }

═══════════════════════════════════════════════════════
STEP 10: TESTER (post_coding)
═══════════════════════════════════════════════════════
- Adds edge case tests:
  - testExpiredToken_returns401
  - testMalformedToken_returns401
  - testMissingAuthHeader_returns401
  - testValidToken_passes
- Coverage: 87% on new files ✅
- Updates test_report.json

═══════════════════════════════════════════════════════
STEP 11: GUARDIAN
═══════════════════════════════════════════════════════
- Fetches SonarQube baseline
- Runs analysis on 4 changed files only
- SonarQube: GREEN ✅
- Coverage: 87% ≥ 80% ✅
- Security: no hardcoded secrets ✅ (jwt.secret in config, not code)
- Writes quality_report.json: { verdict: "PASS", issues: 0 blocking }

═══════════════════════════════════════════════════════
STEP 12: GATE-2 (YOU)
═══════════════════════════════════════════════════════
  Quality Gate:  PASS
  Coverage:      87% on modified files
  Issues:        0 blocking | 1 warning
  Changed files: JwtAuthFilter.java, SecurityConfig.java, pom.xml, application.properties
  SonarQube:     GREEN

YOU: "Approve" ✅

═══════════════════════════════════════════════════════
STEP 13: PIPELINE-OPS
═══════════════════════════════════════════════════════
- Branch: feature/EPMICMPAT-99-jwt-auth
- Stages only 4 files from changes.json
- Commits: "EPMICMPAT-99: Add JWT Authentication - Implement JWT filter and SecurityConfig"
- Pushes → triggers Jenkins build #203
- Monitors every 4 min → SUCCESS after 12 min
- Writes pipeline_status.json

═══════════════════════════════════════════════════════
STEP 14: GATE-3 (YOU)
═══════════════════════════════════════════════════════
  Branch:   feature/EPMICMPAT-99-jwt-auth
  Build #:  203
  Status:   SUCCESS

YOU: "Approve" ✅

═══════════════════════════════════════════════════════
STEP 15: RAISE MR
═══════════════════════════════════════════════════════
- Creates MR !127 on GitLab
- Title: "EPMICMPAT-99: Add JWT Authentication"
- Description: AC checklist, files changed, test results, quality gate
- Updates Jira to "In Review"
- Returns: "MR !127 created at https://githyd.epam.com/.../merge_requests/127"

🎉 DONE!
```

### Files Generated During This Run

```
.agents/state/run-20260508-EPMICMPAT-99/
├── requirement.json          ← Analyst (Step 2)
├── context_snapshot.json     ← Scout (Step 4)
├── plan.json                 ← Planner (Step 5)
├── api_contract.json         ← Planner (Step 5)
├── review.json               ← Reviewer (Step 6)
├── test_report.json          ← Tester (Step 8, updated Step 10)
├── changes.json              ← Coder (Step 9)
├── quality_report.json       ← Guardian (Step 11)
└── pipeline_status.json      ← Pipeline-Ops (Step 13)
```

---

## 11. System Validation — Problems Found

### ✅ What Works Well

| Strength | Why It's Good |
|----------|---------------|
| File-based state | Simple, debuggable, survives crashes, no DB needed |
| Scout pattern | Massive token savings — one reader for all agents |
| TDD ordering | Tests before code ensures quality by design |
| 3 human gates | Right balance of control vs automation |
| Retry logic | Graceful failure with configurable retries |
| Parallel execution | kb_publish ∥ tdd_tests saves time |
| Scoped quality checks | Guardian only scans changed files |
| api_contract.json | Eliminates signature guessing by coder/tester |
| Skills system | Reusable recipes ensure consistency |
| Startup Protocol | Agents read artifacts in priority order |

### ⚠️ Problems Found

| # | Issue | Severity | Detail |
|---|-------|----------|--------|
| 1 | **Orchestrator is a mega-prompt** | High | `orchestrate.md` is 856 lines with ALL workflow logic inline. It doesn't parse `feature.yaml` — the YAML is documentation, not executable. They can drift apart. |
| 2 | **No real workflow engine** | High | There's no YAML parser/executor. The AI "interprets" the 856-line prompt. Non-deterministic. |
| 3 | **Orchestrator duplicates YAML** | Medium | Workflow logic exists in BOTH `feature.yaml` AND `orchestrate.md` — dual maintenance burden. |
| 4 | **Redundant Scout calls** | Low | Planner and Coder both have `can_call: [scout]` even when `context_snapshot.json` already has everything needed. |
| 5 | **Agent memory underutilized** | Medium | Only guardian, devops, and tdd-test-architect have memory entries. Coder, planner, analyst don't persist learnings. |
| 6 | **Token waste on retries** | Medium | Full agent re-invocation on retry re-reads ALL state files, even unchanged ones. |
| 7 | **No state checksums** | Low | No way to detect if a state file was corrupted between stages. |
| 8 | **No resume capability** | Medium | If the workflow crashes mid-execution, there's no way to resume from the last completed stage. |
| 9 | **Hooks have hardcoded paths** | Low | `log-file-changes.ps1` references a specific user's directory path. |
| 10 | **No dry-run mode** | Low | Can't preview what would happen without executing. |
| 11 | **Model mismatch** | Low | Planner and Guardian use `opus` (most expensive) but `feature.yaml` overrides them to `sonnet` in prompts. Inconsistency. |
| 12 | **No inter-stage validation** | Medium | No check that expected output files exist before the next stage starts. A missing `context_snapshot.json` could cascade failures. |

---

## 12. Suggested Improvements

| # | Improvement | Impact | Effort |
|---|------------|--------|--------|
| 1 | **Make YAML executable** — build a workflow engine that parses `feature.yaml` and dispatches agents, replacing the mega-prompt | High | High |
| 2 | **Add resume capability** — persist completed stage IDs; on crash, resume from last checkpoint | High | Medium |
| 3 | **Add inter-stage validation** — before each stage, verify required input files exist and are valid JSON | Medium | Low |
| 4 | **Extend agent memory** — coder should remember common patterns, tester should remember flaky test areas | Medium | Low |
| 5 | **Add dry-run mode** — show what stages would execute without running them | Low | Low |
| 6 | **Incremental retry context** — on retry, only re-read changed artifacts, not everything | Medium | Medium |
| 7 | **Split orchestrator** — per-workflow `.md` files instead of one 856-line file | Medium | Medium |
| 8 | **State file versioning** — add schema version + checksum to each JSON artifact | Low | Low |
| 9 | **Fix hardcoded hook paths** — use relative paths or environment variables | Low | Low |
| 10 | **Add observability** — metrics on agent token usage, execution time per stage, retry counts | Medium | Medium |

---

## 13. Interview & Presentation Cheat Sheet

### One-Liner
> "We built an AI-powered SDLC system where 9 specialist agents deliver Jira stories end-to-end — from ticket to merge request — with TDD, quality gates, and 3 human approval checkpoints, all coordinated through file-based state passing."

### 30-Second Pitch
> "Instead of one AI doing everything, we have a team of specialist AI agents. An Analyst reads the Jira ticket. A Scout maps the codebase once and creates a compact snapshot that all other agents reuse — saving 95% of token costs. A Planner creates a TDD-ordered task DAG. A Tester writes failing tests FIRST. A Coder implements minimum code to pass them. A Guardian checks quality via SonarQube. A Pipeline agent builds and creates the merge request. Humans approve at 3 gates. Everything communicates through JSON files on disk — no databases, no vector stores, totally debuggable."

### Key Talking Points

1. **Multi-agent specialization** — 9 agents with single responsibilities, not one monolithic prompt
2. **Token optimization** — Scout reads codebase once → 2KB snapshot replaces 500K of file reads
3. **TDD-first** — Tests written before code, ensuring quality by design
4. **Human-in-the-loop** — 3 gates prevent AI from making unchecked mistakes
5. **File-based state** — JSON artifacts on disk (simple, debuggable, crash-safe)
6. **MCP integration** — AI natively talks to Jira, Jenkins, GitLab, SonarQube
7. **Retry/rollback** — Failed stages loop back with feedback (configurable max retries)
8. **DAG execution** — Parallel tasks where dependencies allow
9. **Skills system** — Reusable recipes ensure consistency across agents

### "How Is This Different From Just Using ChatGPT?"

> "ChatGPT is one brain doing everything in one session. Our system is a team of brains — each with limited tools, limited scope, and mandatory human checkpoints. The key difference is **state management**: outputs from each specialist are saved as JSON files that the next specialist reads. This means agents don't re-read the entire codebase, and you can inspect/debug every decision the AI made by looking at the state files."

### "What's the Biggest Technical Challenge?"

> "Context window management. AI models have a 200K token limit. Our codebase is 500K+ tokens. The Scout pattern solves this — one cheap agent reads the repo once and creates a 2KB summary. Every other agent works from that summary instead of scanning the whole repo. This reduces total token consumption by ~95%."

### "What Would You Improve?"

> "The orchestrator is an 856-line mega-prompt that duplicates the workflow YAML. I'd build a real workflow engine that parses the YAML directly, add crash-resume capability, and extend agent memory so the system learns from past mistakes across runs."

---

## 14. Beginner-Friendly Glossary

| Term | Plain English |
|------|--------------|
| **Agent** | An AI persona with a specific job (like a team member) |
| **Subagent** | An agent called by another agent (Scout is the main one) |
| **Orchestrator** | The "project manager" that coordinates all agents |
| **Workflow** | A recipe of stages that delivers a piece of work |
| **Stage** | One step in a workflow, run by one agent |
| **Gate** | A pause where a human must approve before continuing |
| **State directory** | A folder holding all JSON files for one workflow run |
| **context_snapshot.json** | A compact summary of the codebase that all agents reuse |
| **api_contract.json** | Exact method signatures so the coder knows what to build |
| **DAG** | Directed Acyclic Graph — task ordering with parallelism |
| **TDD** | Test-Driven Development — write tests first, then code |
| **MCP** | Model Context Protocol — how AI talks to Jira, Jenkins, etc. |
| **Skill** | A reusable step-by-step recipe (like running Maven tests) |
| **Command** | What you type to trigger a workflow (e.g., `/orchestrate deliver`) |
| **Quorum** | Majority agreement (used in the cache system being built) |
| **Token** | A unit of text the AI processes — more tokens = more cost |
| **Context window** | Maximum text the AI can "see" at once (~200K tokens) |
| **Haiku/Sonnet/Opus** | AI model tiers: cheap/smart/smartest |
| **YAGNI** | "You Ain't Gonna Need It" — don't build what's not needed |
| **SonarQube** | A tool that checks code quality, security, and coverage |
| **Jenkins** | A CI/CD tool that builds and tests code automatically |
| **GitLab MR** | Merge Request — a proposal to merge code into the main branch |
| **Startup Protocol** | The mandatory order in which an agent reads its input files |
| **Retry** | Automatically re-running a failed stage with feedback |
| **Inline plan** | A mini-plan embedded in requirement.json (for simple bugs) |
| **Run state** | Temporary files for the current workflow (deleted after) |
| **Agent memory** | Permanent lessons learned across multiple runs |

---

*Generated on 2026-05-08. Source: deep analysis of `.claude/` folder in EdgeFabric Atlas project.*

