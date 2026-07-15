# EdgeFabric Atlas — Agentic Ops Plan

> **Date:** May 2, 2026
> **Status:** Draft — Pending Review
> **Author:** Platform Engineering
> **Scope:** High-level plan for an AI-driven operations layer on top of EdgeFabric Atlas

---

## Table of Contents

1. [Goal](#1-goal)
2. [Current Observability State](#2-current-observability-state)
3. [What We Are Adding](#3-what-we-are-adding)
4. [High-Level Architecture](#4-high-level-architecture)
5. [Component Breakdown](#5-component-breakdown)
   - [Log Aggregation — Loki + Promtail](#51-log-aggregation--loki--promtail)
   - [MCP Observe Server](#52-mcp-observe-server)
   - [MCP Act Server](#53-mcp-act-server)
   - [Ops Agent](#54-ops-agent)
6. [Agent Trigger Modes](#6-agent-trigger-modes)
7. [Human Approval Flow](#7-human-approval-flow)
8. [Alert-to-Action Runbook Summary](#8-alert-to-action-runbook-summary)
9. [Delivery Phases](#9-delivery-phases)
10. [Azure Deployment Impact](#10-azure-deployment-impact)
11. [Technology Choices](#11-technology-choices)
12. [Open Decisions](#12-open-decisions)

---

## 1. Goal

Shift EdgeFabric Atlas from **passive observability** (humans watching Grafana dashboards) to **proactive AI-assisted operations** — where an intelligent agent continuously monitors the system, explains its condition, proposes remediation actions, and executes them only after a human approves.

The system must:
- Give operators a plain-English view of system health at any time.
- Automatically investigate Prometheus alerts and identify root causes.
- Propose ranked remediation actions with risk levels and rollback steps.
- Execute approved actions via existing EdgeFabric REST APIs and container operations.
- Never take destructive action without explicit human approval.

---

## 2. Current Observability State

### What Exists

| Layer | Technology | Coverage |
|-------|-----------|---------|
| Metrics | Prometheus + Grafana | All 5 services scrape `/actuator/prometheus` every 5s. SLO recording rules and burn-rate alerts are defined. |
| Dashboards | Grafana `atlas-observability.json` | Latency histograms, cache hit/miss, eviction rate, SWIM probe latency, quorum write results. |
| Alerts | `prometheus-alerts.yml` | 7 SLO alerts: availability, read latency, write latency, cache hit rate — both fast-burn and slow-burn windows. |
| Service Health | Spring Actuator `/actuator/health` | Per-service health exposed; used by Docker healthcheck probes. |
| SWIM Diagnostics | `GET /swim/health` on each cache node | Member count, suspicion timers, incarnation number per node. |
| MDC Tracing | `X-Correlation-ID` propagation | All requests carry a correlation ID through LB → cache node logs. Togglable at runtime. |

### Gaps

| Gap | Impact |
|-----|--------|
| No log aggregation | Container logs exist only per-container. No cross-service log search. No correlation by `X-Correlation-ID`. |
| Alertmanager not wired | Prometheus fires alerts into a void — no routing to any receiver. |
| No automated response | Humans must notice anomalies on dashboards and intervene manually. |
| No natural language interface | Operators must know PromQL, SWIM protocol, and 4 different REST APIs to diagnose anything. |

---

## 3. What We Are Adding

```
Loki + Promtail   →  centralized log aggregation (complements existing Prometheus metrics)
MCP Observe       →  read-only tool server: metrics + logs + health + node state
MCP Act           →  gated action server: remediation actions, human-approved execution only
Ops Agent         →  LLM-based agent: monitors, explains, proposes, and executes
Alertmanager      →  connects existing Prometheus alerts to the Ops Agent webhook
```

---

## 4. High-Level Architecture

```
┌───────────────────────────────────────────────┐
│              Human / Operator                  │
│    (REST API / Slack / Teams / chat UI)         │
└────────────────┬──────────────────┬────────────┘
                 │  status/question  │  approve action
                 ▼                  ▼
      ┌──────────────────────────────────────┐
      │             Ops Agent  :8100          │
      │  • Periodic health monitor (5 min)   │
      │  • Alert webhook receiver            │
      │  • Manual query handler              │
      │  • Human approval manager            │
      │  • Post-action verifier (60s delay)  │
      └────────────┬──────────────┬──────────┘
                   │              │
           observe │              │ act (post-approval only)
                   ▼              ▼
  ┌────────────────────┐  ┌────────────────────┐
  │   MCP Observe      │  │   MCP Act          │
  │   (read-only)      │  │   (gated actions)  │
  └────────────────────┘  └────────────────────┘
       │         │                │         │
  Prometheus   Loki          Docker      Spring REST
  + Actuator   Logs          Socket      APIs (SR, LB,
  + SWIM APIs  (Promtail)    + Azure     CN, Rebalance)
```

**Key principle:** MCP Observe only reads. MCP Act only writes — and only when explicitly told to after human approval. The agent never bypasses the approval gate.

---

## 5. Component Breakdown

### 5.1 Log Aggregation — Loki + Promtail

**What it does:**
Collects structured logs from every EdgeFabric container and stores them in a central Loki instance. Grafana gets Loki as a second datasource alongside Prometheus, enabling metric + log correlation in a single panel.

**What gets collected:**
All containers on the network — `service-registry`, `load-balancer`, `cache-node-1/2/3`, `rebalance-service`, `mosquitto`. Logs are labelled by service name, container name, log level, and `correlationId`.

**Why it matters for the Agent:**
The Ops Agent can query logs for error patterns, SWIM state transitions, WAL recovery events, and trace specific requests end-to-end using the `X-Correlation-ID` that all three Spring Boot services already propagate.

**New infrastructure:**
- Loki container (log storage, `:3100`)
- Promtail container (log collector, reads Docker socket)
- Alertmanager container (connects Prometheus alerts to Agent webhook, `:9093`)

---

### 5.2 MCP Observe Server

**What it is:** A Python MCP server (`:8200`) exposing **read-only tools** that the Ops Agent calls to understand the current system state.

**Data sources it wraps:**

| Source | What the Agent can ask |
|--------|----------------------|
| Prometheus HTTP API | SLO values, latency percentiles, hit/miss rates, eviction rates, quorum success rate, node call latency per instance |
| Loki HTTP API | Error logs by service, logs by `correlationId`, SWIM event log lines, WAL recovery logs, error count ranked by service |
| Spring Actuator `/actuator/health` | Health status for LB and each cache node |
| `GET /swim/health` + `GET /swim/members` (cache nodes) | SWIM member states, suspicion timer counts, incarnation numbers |
| `GET /cache/registered-nodes` (Load Balancer) | Nodes currently on the consistent hash ring |
| `GET /registry/nodes/registered-nodes` (Service Registry) | Nodes in SR's in-memory store — comparing with LB view detects ring/registry drift |
| `GET /internal/rebalance/status` (Load Balancer) | Whether a rebalance is in progress, paused, or idle — rebalancing is coordinated by the LB, not a separate service |

**Design rule:** Every tool is idempotent and causes zero side effects.

---

### 5.3 MCP Act Server

**What it is:** A Python MCP server (`:8300`, internal network only) exposing **gated action tools**. Every tool has a `dry_run` flag that defaults to `True`. In dry-run mode the tool returns a structured `ActionProposal` describing what would happen without doing anything. The agent only calls with `dry_run=False` after receiving explicit human approval.

**Actions available:**

| Action | Target API | Risk Level |
|--------|-----------|-----------|
| Deregister a dead node from Service Registry | `DELETE /registry/nodes/deregister` on Service Registry | 🟡 Low |
| Force SWIM rejoin for an isolated node | `POST /swim/join` on seed cache node | 🟡 Low |
| Toggle MDC tracing on/off | `POST /actuator/tracing` on Load Balancer | 🟢 Minimal |
| Trigger rebalance | `POST /internal/rebalance/start` on Load Balancer | 🟠 Medium |
| Pause / Resume / Cancel rebalance | `POST /internal/rebalance/pause\|resume\|cancel` on Load Balancer | 🟡 Low |
| Adjust rebalance throttle speed | `PUT /internal/rebalance/throttle` on Load Balancer | 🟡 Low |
| Restart a container | Docker socket `POST /containers/{name}/restart` | 🟠 Medium |
| Start / Stop Azure VM *(Phase 5 only)* | Azure SDK on resource group `epm-icmp` | 🔴 High |

**Every `ActionProposal` includes:**
- What the action does in plain English
- Expected outcome after execution
- Risk level
- Rollback steps if the action makes things worse

**Security:** MCP Act is not exposed outside the internal network. Docker socket is mounted only into this container. Azure VM operations are disabled by default and gated by a separate config flag.

---

### 5.4 Ops Agent

**What it is:** A Python FastAPI service (`:8100`) that wraps an LLM (GPT-4o) with the MCP Observe and MCP Act tool sets, manages the human approval loop, and exposes a REST API for operators and the Alertmanager webhook.

**Every LLM call is given live context including:**
- Current SLO values vs targets (availability, read latency, write latency, hit rate, quorum success)
- Number of nodes on the hash ring and in the Service Registry
- SWIM suspicion timer counts per node
- Currently firing Prometheus alerts
- Recent error/warn log lines (last 5 minutes, all services)
- Key architecture facts (replication=3, quorum=2, WAL recovery is automatic, etc.)

**REST API exposed:**

| Endpoint | Purpose |
|----------|---------|
| `GET /health` | Agent liveness |
| `GET /agent/status` | Last health digest, pending approvals, recent action history |
| `POST /agent/query` | Ask the agent a free-text operations question |
| `POST /agent/alert` | Alertmanager webhook — triggers automatic investigation |
| `POST /agent/approve/{id}` | Approve a pending action proposal |
| `POST /agent/reject/{id}` | Reject a pending proposal |
| `GET /agent/history` | Past N actions with execution status and post-action verification |

---

## 6. Agent Trigger Modes

### Periodic (every 5 minutes)
The agent collects current SLO values, active alerts, node count, and error log count, then generates a plain-English **health digest**:

> *"✅ System healthy. 3 nodes online. P99 read 45ms (SLO <100ms). Hit rate 78% (SLO ≥70%). No active alerts."*
>
> *"⚠️ WARNING: cache-node-2 has 3 active SWIM suspicion timers. Error rate 1.3% (SLO <1%). Recommend investigating."*

The digest is stored in `/agent/status` and sent to the configured notification channel.

---

### Alert-Driven (Prometheus Alertmanager → `POST /agent/alert`)
When an alert fires, the agent automatically:
1. Identifies the affected service and node from alert labels.
2. Calls the relevant MCP Observe tools to gather evidence (error logs, SWIM state, latency data).
3. Produces a root-cause analysis in plain English.
4. Proposes 2–3 ranked remediation actions with risk levels and rollback steps.
5. Presents them to the human and waits for approval.
6. After execution, re-observes after 60 seconds and reports whether the issue resolved.

---

### Manual Query (`POST /agent/query`)
An operator can ask the agent anything in natural language:
> *"Why is the cache hit rate dropping on node-3?"*
> *"What happened to node-2 in the last 30 minutes?"*
> *"Is there an ongoing rebalance and is it healthy?"*

The agent selects the appropriate observation tools, runs them, and returns a plain-English answer with optional action proposals.

---

## 7. Human Approval Flow

```
Agent proposes action
        │
        ▼
ActionProposal sent to human (notification channel)
  • What: "Restart container cache-node-2"
  • Why: "Node isolated in SWIM — 3 suspicion timers, 340ms P95 latency"
  • Expected outcome: "Node rejoins SWIM in ~30s, latency returns to normal"
  • Risk: Medium
  • Rollback: "If node fails to rejoin → deregister from SR (action 2)"
        │
        ▼ Human approves (approve/{id}) or rejects / ignores
        │
        ▼ (approved)
Agent calls MCP Act with execution mode
        │
        ▼
Agent waits 60 seconds
        │
        ▼
Agent re-observes: SWIM state, latency, SLO status
        │
        ▼
Agent reports resolution outcome
```

**Proposals expire after 30 minutes** if not approved — to prevent stale actions from executing after the situation has changed.

---

## 8. Alert-to-Action Runbook Summary

| Alert | What Agent Investigates | Actions Proposed |
|-------|------------------------|-----------------|
| `SLO_AvailabilityFastBurn` (critical) | Error logs on LB, SWIM health all nodes, per-node call latency | 1. Restart highest-error node · 2. Deregister dead node · 3. Trigger rebalance |
| `SLO_AvailabilitySlowBurn` (warning) | Error count by service, recent LB warn logs | 1. Enable tracing to correlate · 2. Investigate prompt |
| `SLO_ReadLatencyFastBurn` (critical) | Per-node call latency, SWIM state, eviction rate, cache node error logs | 1. Restart slowest node · 2. Trigger rebalance if ring unbalanced |
| `SLO_ReadLatencySlowBurn` (warning) | Cache store size, eviction rate, SWIM probe latency | 1. Speed up rebalance throttle · 2. Monitor for escalation |
| `SLO_WriteLatencyFastBurn` (critical) | Quorum success rate, node latency, rebalance status | 1. Pause rebalance (if running) · 2. Restart slowest node |
| `SLO_WriteLatencySlowBurn` (warning) | Rebalance metrics, cache store size | 1. Slow down rebalance throttle |
| `SLO_CacheHitRateLow` (warning) | Hit rate per node, eviction rate, store size, node error logs | 1. Investigate eviction pressure · 2. Trigger rebalance if nodes changed |
| Node SWIM DEAD *(log-detected)* | SWIM health all nodes, SWIM event logs, SR vs LB node list | 1. Deregister dead node from SR · 2. Force SWIM rejoin · 3. Restart container |

---

## 9. Delivery Phases

### Phase 1 — Log Aggregation
Add Loki, Promtail, and Alertmanager to `docker-compose.yml`. Wire Prometheus to Alertmanager. Add Loki as a Grafana datasource. Validate log collection and cross-service log search by `correlationId`.

**Outcome:** Centralized logs visible in Grafana. Alerts routed (ready for Phase 4).

---

### Phase 2 — MCP Observe Server
Build `mcp-observe` Python module with all read-only tool implementations. Connect to Prometheus, Loki, Actuator endpoints, SWIM APIs, SR, LB. Run in Docker alongside existing stack.

**Outcome:** All system state queryable by an MCP-compatible client.

---

### Phase 3 — MCP Act Server
Build `mcp-act` Python module with all action tool implementations. All tools default to `dry_run=True`. Test each action in dry-run against staging stack to validate `ActionProposal` output.

**Outcome:** Actions describable and executable via MCP protocol, fully gated.

---

### Phase 4 — Ops Agent
Build `ops-agent` Python service. Wire to MCP Observe + Act. Implement all three trigger modes (periodic, alert-driven, manual). Implement approval manager with expiry. Connect Alertmanager webhook.

**Outcome:** End-to-end Agentic Ops operational. Agent monitors, explains, proposes, executes with approval.

---

### Phase 5 — Azure & Notification Integration
Deploy `OpsAgentVM` on Azure. Deploy Loki/Promtail/Alertmanager to appropriate VMs. Configure Teams/Slack notification channel for health digests and approval requests. Add Azure VM-level actions to MCP Act (gated by config flag, off by default).

**Outcome:** Production Agentic Ops running on Azure with operator notification channel.

---

## 10. Azure Deployment Impact

> **Note:** All phases (1–4) are completed **locally via Docker Compose** first. Azure deployment planning and VM allocation happen only after the full stack is validated locally.

### Confirmed Azure VM Topology (from `Jenkinsfile`)

| VM | Services Running | Notes |
|----|-----------------|-------|
| `ServiceRegistryVM` | `service-registry`, `mosquitto` | Central node registry + MQTT broker |
| `LoadBalancerVM1` | `load-balancer-service` | Primary LB — behind Azure frontend IP `52.140.53.197`; also owns rebalance coordination logic |
| `LoadBalancerVM2` | `load-balancer-service` | Secondary LB — same frontend IP |
| `CacheNodeVM1` | `cache-node-service` (:8081, UDP:9081) | Dedicated VM per cache node |
| `CacheNodeVM2` | `cache-node-service` (:8082, UDP:9082) | Dedicated VM per cache node |
| `CacheNodeVM3` | `cache-node-service` (:8083, UDP:9083) | Dedicated VM per cache node |

> **Note:** There is no separate `RebalanceVM`. Rebalancing is coordinated by the Load Balancer service and executed by the Cache Nodes directly. The `rebalance-service` module is embedded into the LB/cache-node flow — no standalone deployment.

### New VM Required (Phase 5 — Azure rollout)

| VM | Services | Purpose |
|----|---------|---------|
| `OpsAgentVM` (Standard_B2s) | `mcp-observe`, `mcp-act`, `ops-agent` | Isolated from cache serving path; Docker socket access scoped here only |

### Changes to Existing VMs (Phase 5)

| VM | Addition |
|----|---------|
| `ServiceRegistryVM` | Add `loki` container (central log store) |
| `LoadBalancerVM1` | Add `alertmanager` container |
| All VMs | Add `promtail` container (ships logs to Loki on SR VM) |

### Deployment Order Update (Phase 5 — Azure)

The Agentic Ops stack starts **last** — after all cache nodes are healthy and Prometheus is running:

```
Existing stack (unchanged order) → Loki + Promtail → Alertmanager → MCP Observe + MCP Act → Ops Agent
```

---

## 11. Technology Choices

### MCP SDK / Language — Decision

Three realistic candidates were evaluated:

| | Python 3.12 | TypeScript / Node.js | Java 21 + Spring AI |
|-|-------------|---------------------|---------------------|
| **MCP SDK maturity** | ✅ Official `mcp` SDK + `FastMCP` wrapper — most examples, most docs | ✅ Official `@modelcontextprotocol/sdk` — equally mature, same spec | 🟡 Spring AI MCP is new (added 2024) — fewer examples, less community content |
| **Agentic framework ecosystem** | ✅ LangGraph, LangChain, AutoGen, CrewAI — all Python-first | 🟡 LangChain.js exists; fewer agentic frameworks | 🟡 Spring AI Agent support is early-stage; no equivalent of LangGraph |
| **AI assistant comfort (Claude/Copilot generating code)** | ✅ AI generates very clean Python for agentic patterns — huge training corpus | ✅ Good, especially for simple MCP tool servers | 🟡 Spring AI Java patterns are newer — AI assistants produce more boilerplate, more compilation errors |
| **EPAM Dial integration (OpenAI-compatible API)** | ✅ `openai` Python SDK → just change `base_url` | ✅ `openai` Node.js SDK → same | ✅ Spring AI OpenAI adapter → change `base-url` property |
| **FastAPI for agent REST API** | ✅ Native — async, auto-generates OpenAPI UI | 🟡 Express.js (comparable but less ergonomic for AI) | 🟡 Spring MVC/WebFlux (more config, heavier) |
| **Docker image size** | ✅ `python:3.12-slim` ~60MB | ✅ `node:22-slim` ~80MB | 🔴 `eclipse-temurin:21` ~270MB (JRE) |
| **AI-assisted development speed** | ✅ Fastest — minimal boilerplate, dynamic typing suits experimental AI code | ✅ Good | 🟡 Slower — compile cycle, strict typing friction during rapid iteration |
| **Operational familiarity** | 🟡 New language in the project | 🟡 New language in the project | ✅ Same language as the main codebase |

**Why not Java / Spring AI:**
The main codebase being Java is a reason to consider it, but the Agentic Ops layer is a **completely separate runtime concern** — it does not import or extend any Java module. It only calls REST APIs and Prometheus/Loki HTTP endpoints. There is zero benefit from language parity, and significant cost: Spring AI's MCP server support is immature, AI assistants generate more boilerplate errors in Java for agentic patterns, and the container overhead is 4× larger.

**Why not TypeScript:**
TypeScript is a strong option and the official MCP SDK is equally mature. However Python wins decisively on the **agentic framework** side — every major agent orchestration library (LangGraph, AutoGen, CrewAI) is Python-first. Since the Ops Agent is the most complex component and will evolve significantly, being able to use LangGraph for structured agent state machines is a real advantage.

> ✅ **Decision: Python 3.12** for `mcp-observe`, `mcp-act`, and `ops-agent`.

---

### Full Stack Choices

| Concern | Choice | Reason |
|---------|--------|--------|
| Language | **Python 3.12** | Best MCP SDK support; richest agentic framework ecosystem; fastest AI-assisted dev speed |
| MCP framework | **`FastMCP`** (wraps official `mcp` SDK) | Decorator-based tool registration — minimal boilerplate; production-ready |
| Agent framework | **LangGraph** (or raw OpenAI tool-use for Phase 4) | Structured state machine for the investigate → propose → approve → act → verify cycle |
| Agent REST API | **FastAPI** | Async-first; production-grade; auto-generates OpenAPI/Swagger UI out of the box |
| Scheduler | **APScheduler** | Production-grade cron/interval scheduler — periodic health monitor every 5 min |
| LLM provider | **EPAM Dial** (GPT-4o or equivalent) | Per-token, EPAM-managed; OpenAI-compatible API — `openai` Python SDK, change only `base_url` |
| LLM future option | Ollama + Llama 3.1 (self-hosted GPU VM) | Zero token cost; fully air-gapped; same OpenAI-compatible API — zero code change to switch |
| Log aggregation | **Grafana Loki + Promtail** | Grafana ecosystem; LogQL; integrates with existing Grafana Prometheus datasource |
| Alert routing | **Prometheus Alertmanager** | Native Prometheus integration; webhook receiver — forwards alerts to `POST /agent/alert` |

---

## 12. Open Decisions

These four questions require stakeholder input before implementation begins:

---

### Decision 1: LLM Backend

| Option | Cost | Quality | Privacy |
|--------|------|---------|---------|
| Azure OpenAI (GPT-4o) | Per-token | ⭐⭐⭐⭐⭐ | Stays in Azure |
| **EPAM Dial (GPT-4o or equivalent)** | **Per-token** | **⭐⭐⭐⭐⭐** | **External — leaves Azure VNet** |
| Ollama + Llama 3.1 on OpsAgentVM | GPU VM cost (fixed) | ⭐⭐⭐ | Fully on-VM |
| OpenAI API (public) | Per-token | ⭐⭐⭐⭐⭐ | Leaves Azure |

**Recommendation:** Azure OpenAI — already in the subscription, stays within the Azure network boundary.

> ✅ **Decision (for now):** Use **EPAM Dial** as the LLM provider (per-token, managed by EPAM). EPAM Dial documentation and integration details will be provided when the Agent phase (Phase 4) begins. Future option: self-hosted GPU VM running Ollama can replace EPAM Dial without changing the agent code (OpenAI-compatible API).

---

### Decision 2: Human Approval Channel

| Option | Effort |
|--------|--------|
| **REST API + Web UI (`:8100`)** | **Low — operators interact via a dedicated UI dashboard** |
| REST API only (`:8100`) — operators call `/agent/approve/{id}` directly | None |
| Microsoft Teams webhook | Low — incoming webhook URL |
| Slack webhook | Low — Slack app setup |
| Jira comment on linked story (Jira MCP already configured) | Medium — Jira MCP integration |

**Recommendation:** Start with REST API only for Phase 1–4. Add Teams webhook for Phase 5 (Azure rollout).

> ✅ **Decision (for now):** **REST API with a Web UI** — the Ops Agent (`ops-agent`) exposes a minimal operator UI at `:8100/ui` where operators can view active proposals, system status, and approve/reject actions in-browser. Teams integration is planned for Phase 5 (Azure rollout) once the local stack is validated.

---

### Decision 3: Azure VM Actions in Phase 1?

The `scale_cache_node` action (VM start/stop) uses the existing `edgefabric_jenkins_sp` service principal, which already has the required RBAC. However, stopping `CacheNodeVM` drops all 3 nodes simultaneously — quorum is immediately lost.

**Recommendation:** Exclude Azure VM-level actions from Phase 1–4. Container-level restart covers the vast majority of failure scenarios. Re-evaluate for Phase 5.

> ✅ **Decision (for now):** Azure VM-level actions are **excluded** from all local phases (1–4). Only container-level actions (Docker restart, Spring REST API calls) are available in MCP Act. Azure VM actions will be re-evaluated and gated behind a config flag during Phase 5 (Azure rollout).

---

### Decision 4: OpsAgentVM Placement

| Option | Cost | Risk |
|--------|------|------|
| **New `OpsAgentVM` (Standard_B2s)** | **+1 VM** | **No contention with existing services; Docker socket isolation** |
| Co-locate on `ServiceRegistryVM` | No new VM | SR is relatively low-traffic; but Docker socket on a registry VM is risky |
| Co-locate on `LoadBalancerVM1` | No new VM | LB is on the critical path; Docker socket on LB VM is undesirable |

**Recommendation:** New `OpsAgentVM` — clean isolation, Docker socket scoped away from the serving path.

> ✅ **Decision (for now):** A **dedicated `OpsAgentVM`** will be provisioned in Phase 5 (Azure rollout). However, all phases 1–4 are completed entirely **locally using Docker Compose** — no Azure VM changes until the full agentic stack is validated in local environment. On Azure, `mcp-observe`, `mcp-act`, and `ops-agent` all run on `OpsAgentVM` as Docker containers.

