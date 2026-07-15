# Ops Agent

AI-driven operations agent for EdgeFabric Atlas. Monitors cluster health, detects anomalies via 12 trigger rules, proposes remediation actions, and executes approved actions — all with a human-in-the-loop safety gate.

---

## Table of Contents

- [Architecture Overview](#architecture-overview)
- [How It Works](#how-it-works)
- [Module Reference](#module-reference)
- [API Endpoints](#api-endpoints)
- [Environment Variables](#environment-variables)
- [LLM Providers](#llm-providers)
- [MCP Server Connections](#mcp-server-connections)
- [Trigger Rules](#trigger-rules)
- [Proposal Lifecycle](#proposal-lifecycle)
- [Tool Reference](#tool-reference)
- [Session Management](#session-management)
- [Running Locally](#running-locally)
- [Docker / Compose](#docker--compose)
- [Web UI](#web-ui)

---

## Architecture Overview

```
                        ┌─────────────────────────────────────┐
                        │            Ops Agent :8100           │
                        │                                      │
                        │  ┌──────────┐    ┌───────────────┐  │
                        │  │ Scheduler│    │  FastAPI HTTP  │  │
                        │  │ (APSched)│    │   endpoints   │  │
                        │  └────┬─────┘    └──────┬────────┘  │
                        │       │                  │           │
                        │  ┌────▼──────────────────▼───────┐  │
                        │  │         Agent Loop             │  │
                        │  │  Layer 1: system.md prompt     │  │
                        │  │  Layer 2: live context         │  │
                        │  │  Layer 3: mode trigger prefix  │  │
                        │  └────┬──────────────────┬────────┘  │
                        └───────┼──────────────────┼───────────┘
                                │                  │
              ┌─────────────────▼───┐    ┌─────────▼────────────┐
              │  mcp-observe :8200  │    │   mcp-act :8300       │
              │  (read-only tools)  │    │  (action tools)       │
              │  SSE transport      │    │  dry_run=True always  │
              └─────────────────────┘    └──────────────────────┘
                        │                          │
              ┌─────────▼──────────────────────────▼────────────┐
              │          EdgeFabric Atlas Cluster                │
              │  service-registry · load-balancer · cache-nodes  │
              │  prometheus · loki · alertmanager · mosquitto    │
              └──────────────────────────────────────────────────┘
```

---

## How It Works

### 1. Periodic Health Check
The APScheduler fires `periodic_health_check()` every `MONITOR_INTERVAL_MIN` minutes (default 10). Each cycle:

1. Calls `get_system_overview` on mcp-observe to build a `HealthSnapshot`.
2. Compares against the previous snapshot — skips LLM if unchanged (except every 3rd cycle, which is a forced check).
3. Evaluates all 12 `TRIGGER_RULES` against the snapshot.
4. If any rule fires, runs the agent loop in `health_check` or `alert` mode.
5. Stores the result in `health_reports` (last 20 kept).

### 2. Agent Loop (Three-Layer Context)
Every LLM invocation in `_run_agent_loop` builds context in three layers:

| Layer | Content | When built |
|-------|---------|------------|
| 1 — System prompt | Architecture facts, SLO table, tool routing rules, output templates | Once, cached |
| 2 — Live context | `get_system_overview` snapshot (SLO pass/fail, node count, drift, errors) | Per invocation |
| 3 — Mode prefix | Per-source instructions (`health_check`, `alert`, `chat`, `verification`) | Per invocation |

The loop runs up to **8 rounds** of LLM → tool-calls → results. History is compressed after round 5 to stay within context limits.

### 3. Human-in-the-Loop
The LLM **always** calls ACT tools with `dry_run=True`. This means:
- The tool call is intercepted and turned into a **proposal**.
- The proposal is stored and exposed via `GET /agent/proposals`.
- Nothing executes until a human calls `POST /agent/approve/{proposal_id}`.
- After approval, a background verification task fires after a tool-specific delay and classifies the outcome as `RESOLVED / PARTIAL / NOT_RESOLVED / IN_PROGRESS`.

---

## Module Reference

| File | Responsibility |
|------|---------------|
| `agent.py` | FastAPI app, lifespan scheduler, all route handlers |
| `config.py` | Frozen dataclass config singleton (`cfg`) — loads all env vars |
| `runtime.py` | Module-level singletons: CLI args, `DEPLOY_MODE`, `AZURE_VM_ACTIONS_ENABLED`, `llm_provider` — exists to break circular imports |
| `loop.py` | `_run_agent_loop()`, `_build_live_context()`, message history compressor |
| `health.py` | `periodic_health_check()`, 3-tier alert cooldown, escalation helpers |
| `models.py` | `HealthSnapshot`, `TriggerEvent` dataclasses; `QueryRequest`, `AlertRequest`, `ModelSwitch` Pydantic models |
| `sessions.py` | In-memory chat session store (30 min expiry, 20-turn rolling window) |
| `state.py` | Shared mutable singletons: `health_reports`, `pending_proposals`, `action_history`, `query_history` |
| `proposals.py` | Proposal lifecycle: WAL pre-check, `_execute_action`, background `_verify_action`, resolution classifier |
| `rules.py` | 12 trigger rule functions + `TRIGGER_RULES` registry |
| `tools.py` | Tool-set definitions, `ALERT_TYPE_TOOL_SETS`, `_filter_tools_for_source` |
| `tool_descriptions.py` | LLM-optimised short descriptions overriding verbose MCP server docstrings |
| `firebase_store.py` | Optional write-through Firebase Firestore persistence for sessions |
| `prompts/system.md` | Layer 1 permanent system prompt |
| `prompts/__init__.py` | `load_system_prompt()`, `TRIGGER_PROMPTS` dict |
| `providers/base.py` | `LLMProvider` ABC, `ToolCall`, `LLMResponse`, `ToolDefinition` dataclasses |
| `providers/factory.py` | `create_provider(name, **kwargs)` factory |
| `providers/epam_dial_provider.py` | EPAM Dial (Azure OpenAI-compatible) provider, Claude model detection |
| `providers/groq_provider.py` | Groq async SDK provider with schema sanitizer and fallback model |
| `templates/dashboard.html` | Dark-theme single-page web UI |

---

## API Endpoints

### Core

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/health` | Liveness — returns provider name and current model |
| `GET` | `/` | Serves the dashboard web UI |

### Agent Operations

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/agent/status` | Summary: latest report, pending proposals, action totals, model name |
| `POST` | `/agent/query` | Synchronous chat query; body: `{"message": "...", "session_id": "..."}` |
| `GET` | `/agent/query/stream` | SSE streaming query; params: `message`, `session_id`, `source` |
| `POST` | `/agent/alert` | Alertmanager webhook receiver |

### Proposals

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/agent/proposals` | List pending proposals (auto-expires stale ones) |
| `POST` | `/agent/approve/{id}` | Approve a proposal; `?force=true` overrides WAL block |
| `POST` | `/agent/reject/{id}` | Reject and discard a proposal |

### History & Sessions

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/agent/reports` | Last 20 health-check reports |
| `GET` | `/agent/history` | Last 30 executed action records with verification results |
| `GET` | `/agent/queries` | Last 20 query history entries |
| `GET` | `/agent/sessions` | Active sessions with turn count and idle time |
| `DELETE` | `/agent/sessions/{id}` | Clear a session |

### Model Management

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/agent/models` | List available models (EPAM Dial only) |
| `PUT` | `/agent/model` | Hot-swap active model at runtime; body: `{"model_id": "..."}` |

### SSE Events (streaming)

Emitted by `/agent/query/stream` and the internal agent loop:

| Event | Payload |
|-------|---------|
| `status` | Progress message string |
| `tool_call` | `{name, arguments}` |
| `tool_result` | `{name, result}` |
| `proposal` | `{id, tool, args, result, created_at}` |
| `done` | Final assistant response text |

---

## Environment Variables

### LLM Provider

| Variable | Default | Description |
|----------|---------|-------------|
| `LLM_PROVIDER` | `epam-dial` | Active provider: `epam-dial`, `groq`, `openai`, `gemini` |
| `LLM_API_KEY` | — | Generic API key fallback (used by docker-compose) |
| `LLM_MODEL` | — | Generic model override (applies to any provider) |

### EPAM Dial

| Variable | Default | Description |
|----------|---------|-------------|
| `EPAM_DIAL_API_KEY` | — | EPAM Dial API key (preferred over `LLM_API_KEY`) |
| `EPAM_DIAL_MODEL` | `anthropic.claude-sonnet-4-6` | Model name |
| `EPAM_DIAL_BASE_URL` | `https://ai-proxy.lab.epam.com` | Proxy base URL |
| `EPAM_DIAL_API_VERSION` | `2023-08-01-preview` | Azure API version |

### Groq

| Variable | Default | Description |
|----------|---------|-------------|
| `GROQ_API_KEY` | — | Groq API key |
| `GROQ_MODEL` | `llama-3.3-70b-versatile` | Primary model |
| `GROQ_FALLBACK_MODEL` | `llama-3.1-8b-instant` | Fallback on 413 / rate-limit |

### MCP & Infrastructure

| Variable | Default | Description |
|----------|---------|-------------|
| `MCP_OBSERVE_URL` | `http://localhost:8200/sse` | mcp-observe SSE endpoint |
| `MCP_ACT_URL` | `http://localhost:8300/sse` | mcp-act SSE endpoint |
| `OPS_AGENT_PORT` | `8100` | HTTP listen port |
| `MONITOR_INTERVAL_MIN` | `10` | Health check interval (minutes) |
| `DEPLOY_MODE` | `local` | `local` (Docker socket) or `azure` (Azure VMs) |
| `AZURE_VM_ACTIONS_ENABLED` | `false` | Unlocks `start_azure_vm` / `stop_azure_vm` ACT tools |

### Firebase (optional)

| Variable | Default | Description |
|----------|---------|-------------|
| `FIREBASE_CREDENTIALS_JSON` | — | Path to service account JSON |
| `FIREBASE_PROJECT_ID` | — | Firebase project ID (for ADC auth) |
| `FIREBASE_COLLECTION` | `ops_agent_sessions` | Firestore collection name |

---

## LLM Providers

### EPAM Dial (default)
Uses an Azure OpenAI-compatible HTTP API via EPAM's AI proxy. Supports up to 64 tools. Automatically detects Claude models and forces `temperature=1.0`. Supports `GET /agent/models` for runtime model listing.

### Groq
Uses the async Groq SDK (Llama/Mixtral). Limited to 15 tools per call. Automatically strips unsupported JSON Schema keys. Falls back to `GROQ_FALLBACK_MODEL` on 413 or rate-limit errors.

### Adding a new provider
Implement the `LLMProvider` ABC in `providers/base.py` (4 methods: `model_name`, `chat`, `format_tool_result`, `format_assistant_message`), then register it in `providers/factory.py`.

---

## MCP Server Connections

Both servers are connected via `fastmcp` SSE transport on every agent invocation.

| Server | Port | Role |
|--------|------|------|
| `mcp-observe` | 8200 | Read-only observation — always connected |
| `mcp-act` | 8300 | Remediation actions — connected only when `use_act_tools=True` |

Tool lists are fetched fresh from both servers on each invocation via `list_tools()`, then narrowed by `_filter_tools_for_source` before being passed to the LLM.

**mcp-act connection failure is non-fatal** — if the act server is unreachable, the agent runs in observe-only mode without raising an error.

---

## Trigger Rules

Evaluated on every health-check cycle against the current `HealthSnapshot`:

| Rule | Alert Type | Severity | Condition |
|------|-----------|----------|-----------|
| `rule_slo_breach` | `latency_breach` | critical | `slo_pass == False` |
| `rule_swim_suspicion` | `swim_failure` | warning | `swim_suspicions > 0` |
| `rule_node_drift` | `node_drift` | warning | LB ≠ SR membership |
| `rule_error_spike` | `error_spike` | warning | total errors > threshold (default 50) |
| `rule_capacity_pressure` | `capacity_pressure` | warning | any node fill ≥ 85% |
| `rule_eviction_spike` | `capacity_pressure` | warning | any node eviction ratio > 0.1 |
| `rule_ttl_stall` | `capacity_pressure` | warning | stale > 500 and expiry rate < 0.01 |
| `rule_hit_rate_degradation` | `capacity_pressure` | warning | cache hit rate trend = "degrading" |
| `rule_mqtt_failure` | `mqtt_failure` | critical | TCP disconnected or subscriber inactive |
| `rule_memory_pressure` | `memory_pressure` | warning | any node heap > 85% |
| `rule_wal_growth` | `swim_failure` | warning | any node WAL > 200 MB |
| `rule_rebalance_stall` | `latency_breach` | warning | rebalance active > threshold (default 300 s) |

### Alert Cooldown (3-tier)
Keyed on `(alert_name, target)` pair to prevent LLM call storms:

| Tier | Condition | Effect |
|------|-----------|--------|
| 1 | Same alert fired within 5 min | Skip LLM entirely |
| 2 | 3rd fire within 15 min | Run with extended tool set |
| 3 | 5th fire within 30 min | Auto-approve flag set |

---

## Proposal Lifecycle

```
LLM calls ACT tool (dry_run=True)
        │
        ▼
  Proposal created → stored in pending_proposals
        │
        ▼
  Human reviews GET /agent/proposals
        │
   ┌────┴────┐
   │         │
APPROVE    REJECT
   │         │
   ▼         ▼
WAL check  Deleted
   │
   ▼
_execute_action (dry_run=False via mcp-act)
   │
   ▼
Stored in action_history
   │
   ▼
BackgroundTask: _verify_action
  (waits tool-specific delay: 20–180 s)
  (runs observe-only agent loop, max 3 rounds)
  (classifies: RESOLVED / PARTIAL / NOT_RESOLVED / IN_PROGRESS)
```

**WAL pre-check**: `restart_container` proposals on a node with WAL > 500 MB are blocked with HTTP 409. Use `?force=true` to override.

**Proposal expiry**: 30 minutes. Expired proposals are auto-pruned on `GET /agent/proposals`.

---

## Tool Reference

### Observe Tools (mcp-observe)

| Tool | Description |
|------|-------------|
| `get_system_overview` | Primary overview — SLO, nodes, drift, SWIM, errors in one call |
| `get_slo_status` | P50/P95/P99 latency vs SLO targets |
| `get_service_health` | Actuator `/health` per service |
| `get_swim_health` | SWIM member count and suspicion timers per node |
| `get_swim_members` | Full SWIM membership list per node |
| `get_lb_registered_nodes` | Nodes on the LB consistent hash ring |
| `get_sr_registered_nodes` | Nodes in the Service Registry |
| `check_node_drift` | LB vs SR membership comparison |
| `get_node_call_latency` | P50/P95/P99 per cache node from Prometheus |
| `get_rebalance_status` | IDLE / IN_PROGRESS / PAUSED, progress, throttle |
| `get_recent_logs` | Loki logs by level, service, and time range |
| `get_error_count_by_service` | Error count ranking by service |
| `get_swim_event_logs` | SWIM state transition history |
| `get_wal_recovery_logs` | WAL recovery confirmation after restart |
| `get_logs_by_correlation_id` | Full trace by `X-Correlation-ID` |
| `query_prometheus` | Custom PromQL queries |
| `get_azure_vm_status` | Azure VM power states |
| `get_azure_vm_ips` | Azure VM IP addresses |
| `get_azure_cluster_health` | Combined Azure VM + actuator health |

### Act Tools (mcp-act)

| Tool | Impact | Description |
|------|--------|-------------|
| `deregister_dead_node` | LOW | Removes dead node from Service Registry |
| `force_swim_rejoin` | LOW | Forces isolated node back into SWIM cluster |
| `start_container` | LOW | Starts a stopped container |
| `toggle_tracing` | MINIMAL | Enables/disables correlation ID injection |
| `control_rebalance` | LOW | Pause / resume / cancel in-progress rebalance |
| `adjust_rebalance_throttle` | LOW | Changes rebalance inter-batch delay |
| `update_lb_config` | LOW | Updates LB Spring property at runtime |
| `update_default_ttl` | LOW | Changes default TTL for new cache entries |
| `update_lru_eviction_ratio` | LOW | Sets LRU eviction capacity threshold |
| `update_cache_node_config` | LOW–MEDIUM | Updates cache node Spring property |
| `restart_container` | MEDIUM | Graceful container restart with auto-recovery |
| `stop_container` | MEDIUM | Stops container (no auto-restart) |
| `trigger_rebalance` | MEDIUM | Starts data rebalance via Load Balancer |
| `update_eviction_policy` | MEDIUM | Switches LRU / LFU / FIFO eviction policy |
| `start_azure_vm` | HIGH | Starts deallocated Azure VM (requires `AZURE_VM_ACTIONS_ENABLED=true`) |
| `stop_azure_vm` | HIGH | Stops/deallocates Azure VM (requires `AZURE_VM_ACTIONS_ENABLED=true`) |

### Tool Filtering by Source

| Source | Observe | Act |
|--------|---------|-----|
| `health_check` | All | 3 only: `force_swim_rejoin`, `deregister_dead_node`, `restart_container` |
| `alert` (typed) | Narrowed per `ALERT_TYPE_TOOL_SETS` | Narrowed per `ALERT_TYPE_TOOL_SETS` |
| `alert` (untyped) | All | All |
| `chat` | All | All |
| `verification` | All | None |

---

## Session Management

- Sessions are identified by an 8-character UUID, auto-created on first query.
- Store up to **20 user+assistant turn pairs** (40 messages). Older turns are trimmed.
- **Expire after 30 minutes** of inactivity — purged lazily on next access.
- Optionally persisted to **Firebase Firestore** (write-through cache — failures are non-fatal).
- Session data: `messages`, `last_active`, `created_at`, `proposals` (list of proposal IDs).

---

## Running Locally

### Prerequisites
- Python 3.12+
- mcp-observe running on port 8200
- mcp-act running on port 8300
- An LLM API key

### Setup

```bash
cd ops-agent
pip install -r requirements.txt
cp .env.example .env   # fill in your keys
python agent.py
```

Agent is available at `http://localhost:8100`.

### CLI flags (override `.env`)

```
--llm-provider    epam-dial | groq | openai | gemini
--llm-api-key     <key>
--llm-model       <model-id>
--mcp-observe-url http://localhost:8200/sse
--mcp-act-url     http://localhost:8300/sse
--monitor-interval 10
--port            8100
```

---

## Docker / Compose

### Standalone build

```bash
docker build -t ops-agent ./ops-agent
docker run -p 8100:8100 \
  -e LLM_PROVIDER=epam-dial \
  -e EPAM_DIAL_API_KEY=<key> \
  -e MCP_OBSERVE_URL=http://mcp-observe:8200/sse \
  -e MCP_ACT_URL=http://mcp-act:8300/sse \
  ops-agent
```

### Via docker-compose (agentops profile)

```bash
# Start the full stack including ops-agent, mcp-observe, mcp-act
docker compose --profile agentops up -d
```

The `agentops` profile brings up `mcp-observe`, `mcp-act`, and `ops-agent` together. The agent waits for both MCP servers to be healthy before starting.

---

## Web UI

The dashboard is served at `http://localhost:8100/` and provides:

- **Stats bar** — active model, monitor interval, pending proposals count, last report time
- **Chat panel** — interactive SSE-streamed chat with session support
- **Reports tab** — last 20 health-check reports
- **Proposals tab** — pending proposals with approve / reject buttons
- **History tab** — executed actions with verification outcomes