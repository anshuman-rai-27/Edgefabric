# EdgeFabric Atlas — `.claude/` SDLC Simulation Explainer

> A short, manager-friendly walkthrough of how the `.claude/` folder turns Claude Code into an AI-driven Software Development Lifecycle.

---

## 1. What This System Is

EdgeFabric Atlas is a distributed in-memory caching platform built in Java 21 / Spring Boot 3.4.1. The `.claude/` folder is a separate layer that sits **on top** of the codebase and automates the *delivery process itself* — not the cache. It uses **10 specialized AI agents** (analyst, architect, planner, reviewer, scout, tester, coder, guardian, pipeline-ops, release-pilot) to simulate every phase of a real SDLC: from picking up a Jira story to merging a Merge Request. It exists so that one engineer can drive a full ticket — analysis, design, TDD, SonarQube, Jenkins, GitLab MR — through governed AI agents instead of doing each step manually.

---

## 2. Architecture Overview

| Layer | What it does | Example file |
|---|---|---|
| **Commands** | Slash entry points the human types (`/orchestrate`, `/bugfix`, `/hotfix`, `/release`, `/spike`) | `commands/orchestrate.md` |
| **Orchestrator** | Runs *inline* in the main Claude session. Classifies the request, picks a workflow, dispatches agents, manages human gates and retries | `commands/orchestrate.md` (767 lines) |
| **Workflows** | 6 declarative pipelines (`simple-bugfix`, `feature`, `complex-feature`, `hotfix`, `release`, `spike`) defining stage order, gates, and retry policy | `agents/workflows/*.yaml` |
| **Agents** | 10 single-purpose specialists, each with own model tier (haiku/sonnet/opus) and restricted tool list | `agents/analyst.md`, `agents/coder.md` … |
| **Skills** | 9 reusable procedures called by agents (Maven test runner, SonarQube triage, Jenkins polling, GitLab MR review, Jira transition, …) | `skills/*/SKILL.md` |
| **Hooks** | Deterministic OS-level guardrails (block edits to shared libs, block secret commits) | `hooks/pre-tool-use/*.ps1` |
| **State bus** | File-based JSON artifacts each agent reads/writes | `.agents/state/run-YYYYMMDD-{issue_id}/*.json` |

### How they work together

```
User Request  (e.g. /orchestrate deliver EPMICMPAT-225)
   ↓
Inline Orchestrator           (commands/orchestrate.md)
   ↓
Workflow Selection            (auto-classified: simple | feature | complex | hotfix | release | spike)
   ↓
Specialized Agents in order   (analyst → planner → reviewer → tester → coder → guardian → pipeline-ops)
   ↓                            each agent reads/writes JSON in .agents/state/run-…/
Skills + MCP Tools            (Maven, SonarQube, Jenkins, GitLab, Jira, Confluence, Azure)
   ↓
Hooks Enforce Guardrails      (no secrets, no core-lib edits)
   ↓
Human Gates (×3)              (plan approval → quality approval → MR approval)
   ↓
Final Delivery                (Jenkins build green + GitLab MR raised + Jira "In Review")
```

---

## 3. SDLC Simulation Flow

Each agent maps to one classic SDLC phase and produces one typed JSON artifact.

| # | SDLC Phase | Agent | Purpose | Produces |
|---|---|---|---|---|
| 1 | **Requirements Triage** | `analyst` (sonnet) | Fetch Jira story, run a gap-analysis interview, classify complexity (simple/medium/complex) and pipeline type | `requirement.json` + `interview_log.md` + Jira → "In Analysis" |
| 2 | **Codebase Discovery** | `scout` (haiku) | Cheap read-only exploration: locate affected files, find existing patterns, map dependencies | `context_maps/exploration_*.json` |
| 3 | **Architecture & Design** | `architect` (opus) | Evaluate ≥2 options per decision, score risks, draft ADRs (only for medium/complex) | `architecture.json` |
| 4 | **Task Planning** | `planner` (opus) | Break the requirement into an atomic task DAG with TDD ordering and effort estimates | `plan.json` |
| 5 | **Plan Review** | `reviewer` (sonnet, *different model from planner*) | Validate AC coverage, DAG validity, standards compliance; publish approved plan to Confluence | `review.json` + Confluence page |
| 6 | **Test Authoring (TDD)** | `tester` (`pre_coding`) | Write failing tests from acceptance criteria — all must fail initially | `test_report.json` (ALL_FAILED) |
| 7 | **Implementation** | `coder` (sonnet) | TDD loop — write minimum code to make tests pass; never modifies tests | source files + `changes.json` |
| 8 | **Coverage & Edge Tests** | `tester` (`post_coding`) | Add edge/regression tests; target ≥80% coverage on changed code | updated `test_report.json` |
| 9 | **Quality Gate** | `guardian` (opus) | SonarQube + lint + coverage + security + diff review; only PASS allows pipeline | `quality_report.json` |
| 10 | **CI/CD Build** | `pipeline-ops` (sonnet) | Branch + commit (only files in `changes.json`) + push + Jenkins trigger + non-blocking cron polling | `pipeline_status.json` |
| 11 | **Code Review (MR)** | `pipeline-ops` (`raise_mr` action) | After build green + human approval, raise GitLab MR with quality checklist | GitLab MR + Jira → "In Review" |
| 12 | **Release Validation** | `release-pilot` (sonnet) | Azure VM health → load test → E2E → regression compare → release notes (release workflow only) | `release_report.json` + Confluence release notes |

---

## 4. Real Example Workflow

**Scenario:** Developer types `/orchestrate deliver EPMICMPAT-225` (a medium feature: add an MQTT degraded-health event from cache-node to load-balancer).

```
1. analyst         → fetches Jira EPMICMPAT-225, 1 interview round
                     → writes requirement.json (complexity=medium, pipeline_type=feature)
                     → Jira "In Analysis"

2. planner (opus)  → reads requirement.json, calls scout (haiku) ×2 to verify file paths
                     → writes plan.json (7 tasks across 3 phases, self-score 0.92/0.88/0.94)

3. reviewer        → validates plan against ACs and standards
                     → writes review.json (verdict: APPROVE)

▶ HUMAN GATE 1     → orchestrator shows plan summary → user clicks Approve

4. reviewer (kb)   → publishes plan to Confluence under parent page 2744702484
                     → Jira "Ready for Dev"

5. tester (pre)    → writes 4 failing tests via maven-test-runner skill (all RED)
                     → updates test_report.json

6. coder           → reads failing tests + plan + architecture; runs Maven after each task
                     → cumulative changes.json (5 files: 3 modified, 2 created)

7. tester (post)   → adds 4 edge cases + 2 regression tests → coverage 91 %

8. guardian (opus) → runs sonarqube-gate-summary skill → PASS, score 9/10
                     → writes quality_report.json

▶ HUMAN GATE 2     → quality summary shown → user Approves

9. pipeline-ops    → git-commit-push skill (stages ONLY files in changes.json)
                     → triggers Jenkins build #1147
                     → orchestrator schedules CronCreate every 4 min (non-blocking)
                     → 3 polls later: SUCCESS, ~600 monitoring tokens

▶ HUMAN GATE 3     → build summary shown → user Approves MR

10. pipeline-ops   → gitlab-mr-review skill (risk=LOW) → creates MR !318 → Jira "In Review"
```

**Total:** ~25 min, ~75 k tokens, 3 human approvals, zero retries, 1 Confluence page, 1 GitLab MR — fully traceable via the JSON artifacts.

---

## 5. Key Innovation

| Why multi-agent matters | Concrete benefit in Atlas |
|---|---|
| **Reduces context overload** | Orchestrator never sees full agent outputs — only `STATUS: pass \| SUMMARY: <one sentence>` plus a JSON file path. Each agent reads only its own inputs from the file bus, so no single context ever holds the whole story. |
| **Improves modularity** | One responsibility per agent. Coder cannot touch Jira; Guardian cannot edit code; Analyst cannot read source. Failures are isolated and replaceable. |
| **Cost discipline** | Model tiering — `haiku` for cheap Scout exploration, `sonnet` for execution, `opus` only for design (architect, planner) and quality (guardian). |
| **Scalability** | Adding a new capability = drop a new `SKILL.md` + registry row. Adding a new SDLC role = drop a new `agents/<name>.md`. No engine rewrite. |
| **Safety** | OS-level PowerShell hooks (`exit 2`) block edits to shared libraries (`hashing-core`, `consistent-hashing-core`) and reject hardcoded secrets — guardrails the LLM cannot prompt-inject around. |
| **Token efficiency at scale** | `pipeline-monitor` skill uses `CronCreate` (4-min cron) instead of inline polling — measured **~3 k vs ~24 k tokens** per 60-min build. |

---

## 6. Final Manager Summary *(1-minute spoken pitch)*

> *"Inside EdgeFabric Atlas's `.claude/` folder we've built an internal AI delivery platform that simulates the full software development lifecycle. When an engineer types `/orchestrate` with a Jira ID, an inline orchestrator picks one of six workflows — bugfix, feature, complex-feature, hotfix, release, or spike — and runs the work through ten specialist AI agents in sequence: an Analyst triages the story, an Architect drafts ADRs, a Planner produces a task DAG, a Reviewer validates it, a Tester writes failing tests, a Coder makes them pass, the Tester returns for coverage, the Guardian runs SonarQube and security scans, and finally Pipeline-Ops commits, triggers Jenkins, and raises the GitLab Merge Request. Each agent runs in its own context window, uses its own model tier — Opus for design, Sonnet for execution, Haiku for cheap exploration — and communicates only through typed JSON files in `.agents/state/`. We have three explicit human approval gates — plan, quality, and MR — and OS-level PowerShell hooks that physically block edits to our shared libraries or any commit that contains a secret. The result is a traceable, governed, multi-agent pipeline that takes a Jira story to a green build and an open MR in roughly twenty-five minutes, with every decision captured for audit in JSON artifacts and Confluence."*

---

*Updated: 2026-05-07 · Source-of-truth: full review of `edgefabric/.claude/` (10 agents · 6 workflows · 9 commands · 9 skills · 4 hooks · 4 in-repo MCP shims).*

