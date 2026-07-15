# EdgeFabric Agentic Ops — Enhancement Plan

> **Date:** May 5, 2026
> **Status:** Draft
> **Author:** Platform Engineering
> **Scope:** 6 planned enhancements to the Agentic Ops stack (mcp-observe, mcp-act, ops-agent)

---

## Table of Contents

1. [Combine mcp-observe, mcp-act, ops-agent into One Module](#1-combine-mcp-observe-mcp-act-ops-agent-into-one-module)
2. [Enhanced Agent Architecture (System Prompt + Context Engineering)](#2-enhanced-agent-architecture-system-prompt--context-engineering)
3. [Dynamic Action Expiry (Per-Task TTL)](#3-dynamic-action-expiry-per-task-ttl)
4. [Post-Action Verification](#4-post-action-verification)
5. [Azure Tools Clarity](#5-azure-tools-clarity)
6. [Model Switching](#6-model-switching)

---

## 1. Combine mcp-observe, mcp-act, ops-agent into One Module

### Current State

Three separate Python processes:
- `mcp-observe` — FastMCP SSE server on `:8200`
- `mcp-act` — FastMCP SSE server on `:8300`
- `ops-agent` — FastAPI service on `:8100`, connects to the two above via SSE transport

`ops-agent` calls the other two over HTTP/SSE using `fastmcp.Client(SSETransport(...))`.
This works locally but adds 2 extra network hops on every agent tool call.

### ✅ Recommendation: Combine — but the RIGHT way (in-process, not port-merge)

**Do NOT** simply merge all three `server.py` files into one giant file. That approach:
- Kills independent restartability (a bug in one component crashes all three)
- Makes container resource profiling impossible
- Breaks the clean MCP protocol boundary (which is what makes the stack testable)

**The right approach:** Keep the three logical modules as Python packages but run them in a **single process** on a single VM using `fastmcp`'s in-process (direct function call) transport instead of SSE.

FastMCP supports this via `Client(transport=mcp_server)` — passing the server object directly instead of a URL. This eliminates the HTTP round-trips while keeping the code separation.

### Architecture After Change

```
ops-agent-unified/
├── agent.py              ← FastAPI + scheduler (unchanged logic)
├── config.py             ← unchanged
├── observe/
│   ├── __init__.py
│   └── tools.py          ← all 21 mcp-observe tools moved here
├── act/
│   ├── __init__.py
│   └── tools.py          ← all 14 mcp-act tools moved here
├── providers/            ← unchanged
└── templates/            ← unchanged
```

Both `observe/tools.py` and `act/tools.py` create their own `FastMCP` instance and register tools. `agent.py` imports both instances directly:

```python
# agent.py  (simplified)
from observe.tools import mcp as mcp_observe_server
from act.tools import mcp as mcp_act_server
from fastmcp import Client

# In-process transport — zero network hops
async with Client(mcp_observe_server) as mcp_observe:
    tools = await mcp_observe.list_tools()
```

**Single Docker container, single process, three logical modules** — the clean contract is preserved, no SSE overhead.

### What changes / what stays the same

| Item | Change |
|------|--------|
| `observe/tools.py` | Copy content of `mcp-observe/server.py`, keep same tools, same logic |
| `act/tools.py` | Copy content of `mcp-act/server.py`, keep same tools, same logic |
| `agent.py` | Change `Client(SSETransport(url))` → `Client(mcp_observe_server)` |
| `config.py` | Remove `mcp_observe_url` and `mcp_act_url` fields (no longer needed) |
| `Dockerfile` | Single Dockerfile for the unified module |
| `docker-compose.yml` | Remove `mcp-observe` and `mcp-act` services, keep `ops-agent` only |

### Ports After Unification

| Port | Purpose | Still needed? |
|------|---------|---------------|
| `:8100` | Ops Agent REST API + Web UI | ✅ Yes |
| `:8200` | mcp-observe SSE | ❌ Remove — in-process |
| `:8300` | mcp-act SSE | ❌ Remove — in-process |

> **Note:** If you want to keep the MCP servers externally accessible (e.g. for direct testing or Claude Desktop integration), you can optionally still start them in background threads alongside the agent. But for production OpsAgentVM deployment, in-process is the correct choice.

### Is there a reason NOT to combine? Yes — one edge case

If you want Claude Desktop (or another MCP client) to call `mcp-observe` tools directly without going through the agent, you need the SSE servers running separately. Decision: keep SSE endpoints available in dev mode (`DEV_MODE=true`), disable them in production unified mode.

---

## 2. Enhanced Agent Architecture (System Prompt + Context Engineering)

### Current State — What's Wrong

The current system prompt in `agent.py` is:

```python
SYSTEM_PROMPT = """You are the EdgeFabric Ops Agent. System: Load Balancer(:8080),
3 Cache Nodes(:8081-8083), Service Registry(:8090). SLOs: P99 read<100ms,
write<150ms, quorum≥99%, errors<1%. ..."""
```

Problems:
1. **Static** — SLO values, node count, alert state are baked in as text, never updated with live data
2. **Too short** — LLM doesn't know WHY certain tools exist or WHEN to use them
3. **No tool guidance** — LLM picks tools by guessing from their descriptions
4. **No investigation protocol** — agent does unstructured tool calls, no ordered investigation path
5. **No tone/output format spec** — health digests are inconsistent across runs

### ✅ Recommendation: Three-Layer Context Architecture

Replace the single static string with a three-layer system:

#### Layer 1 — Static System Prompt (loaded once at startup)

This goes into the `system` role message. It never changes between calls.
It teaches the LLM the architecture, tool routing, investigation protocol, and output format.

```python
STATIC_SYSTEM_PROMPT = """
## Role
You are the EdgeFabric Ops Agent — an AI SRE for a distributed in-memory cache cluster
running on Azure. Your job: observe, diagnose, propose, and (after human approval) act.

## Architecture (never changes)
- Load Balancer (:8080) — consistent hashing, quorum R/W (W=R=2 of 3), read repair
- Cache Nodes (:8081, :8082, :8083) — in-memory KV, LRU eviction, bucket TTL, WAL recovery
- Service Registry (:8090) — node membership store, publishes MQTT NODE_ADDED/REMOVED
- SWIM Protocol — UDP failure detection between cache nodes (ALIVE/SUSPECT/DEAD states)
- Replication factor: 3. Quorum: 2. Losing 2 nodes = ALL cache operations FAIL.
- WAL recovery is AUTOMATIC on restart. Do NOT tell operators to manually recover WAL.

## SLO Targets
| Metric | Target | Breach means |
|--------|--------|-------------|
| P99 read latency | < 100ms | Users experiencing slow reads |
| P99 write latency | < 150ms | Quorum writes degraded |
| Quorum success rate | ≥ 99% | Nodes unreachable or dying |
| Error rate | < 1% | LB or nodes returning 5xx |
| Cache hit rate | ≥ 70% | Eviction pressure or cold start |

## Tool Routing Rules (MANDATORY — follow this or you waste tool calls)
OBSERVE tools = read-only, call freely, parallel when independent
ACT tools = gated, always dry_run=True first, NEVER dry_run=False until human approves

Investigation order for an UNKNOWN anomaly:
  Step 1: get_system_overview()           ← single call, full snapshot
  Step 2: get_swim_health() if nodes show issues
  Step 3: get_recent_logs(level="ERROR")  ← last 10 min
  Step 4: get_node_call_latency()         ← per-node latency breakdown
  Step 5: check_node_drift()              ← LB ring vs SR mismatch?

For a known alert: skip step 1, go directly to the tools relevant to that alert type.

## Action Proposal Rules
- Always propose actions in ORDER of risk (lowest first)
- Never propose restart_container without first checking SWIM health + error logs
- Always mention quorum impact: "Restarting node-X leaves 2 nodes — quorum still met"
- deregister_dead_node is safe ONLY if the node is confirmed DEAD in SWIM
- force_swim_rejoin before restart_container — always try the softer action first

## Output Format
For health digests:
  Line 1: [HEALTHY|DEGRADED|CRITICAL] — one-line summary
  Then: bullet list of SLO status, node count, active issues
  Then: numbered remediation proposals if issues found

For alert investigations:
  1. Root cause (1-2 sentences)
  2. Evidence (bullet: metric name, current value, expected)
  3. Proposed actions (numbered, lowest risk first)

For manual queries: answer concisely in plain English, use tables if comparing values.
"""
```

#### Layer 2 — Live Context Snapshot (injected per call)

Before every LLM call, the agent fetches a snapshot from `get_system_overview()` and injects it as a `user` message before the actual user query. This is the critical missing piece — the LLM gets live system state, not stale architecture text.

```python
async def _build_live_context() -> str:
    """Fetch live system state and format as context prefix."""
    try:
        async with Client(mcp_observe_server) as obs:
            overview = await obs.call_tool("get_system_overview", {})
        
        slo = overview.get("slo", {}).get("slos", {})
        summary = overview.get("summary", {})
        
        lines = [
            "## Live System Context (fetched just now)",
            f"- Services up: {summary.get('services_up', '?')}/5",
            f"- Nodes on LB ring: {summary.get('nodes_on_lb_ring', '?')}",
            f"- Nodes in SR: {summary.get('nodes_in_sr', '?')}",
            f"- Ring-registry drift: {summary.get('ring_registry_drift', '?')}",
            f"- SWIM suspicion timers: {summary.get('swim_suspicion_count', 0)}",
            f"- Overall SLO status: {summary.get('overall_slo_status', '?')}",
            "- SLOs:",
        ]
        for name, data in slo.items():
            status_icon = "✅" if data.get("status") == "OK" else "❌" if data.get("status") == "BREACH" else "⚠️"
            lines.append(f"    {status_icon} {name}: {data.get('current', 'N/A')} (target {data.get('operator','')} {data.get('target','')})")
        
        error_counts = overview.get("error_counts", {}).get("services", [])
        if error_counts:
            lines.append(f"- Error counts last 5 min: {error_counts[:3]}")
        
        return "\n".join(lines)
    except Exception as e:
        return f"## Live Context\nUnavailable: {e}"
```

This live context is prepended to the user message on every call — the LLM always knows the current health state before deciding which tools to call next. This dramatically reduces unnecessary tool calls.

#### Layer 3 — Trigger-Specific Prompt Prefix

Different trigger modes get different prompt prefixes to guide the investigation:

```python
TRIGGER_PROMPTS = {
    "health_check": (
        "Perform a routine health check. Use the live context above as your starting point. "
        "Only call additional tools if the live context shows issues or warnings. "
        "Produce a health digest in the specified format."
    ),
    "alert": (
        "A Prometheus alert has fired (details below). This is a PRIORITY investigation. "
        "Follow the investigation protocol for the alert type. "
        "Produce a root-cause analysis and propose remediation actions."
    ),
    "chat": (
        "Answer the operator's question using the live context and additional tool calls as needed. "
        "Be concise and precise."
    ),
}
```

#### How the final message list looks

```
[system]:   STATIC_SYSTEM_PROMPT
[user]:     LIVE_CONTEXT_SNAPSHOT  (injected automatically)
[user]:     TRIGGER_PROMPT + actual user message / alert payload
[assistant]: ...
[tool]:     ...
```

### Additional Context Engineering Improvements

| Improvement | Description | Impact |
|-------------|-------------|--------|
| **Tool description trimming** | Current: first 200 chars of each tool description. Better: custom short descriptions per tool optimized for LLM routing, not human reading | Reduces tool selection errors |
| **Tool count limit by trigger** | Health check: expose only OBSERVE tools + 3 core ACT tools. Alert: full tool set. Chat: full tool set | Reduces token waste + confusion |
| **Conversation history compression** | After 5 tool rounds, summarize earlier tool results into 1 message instead of keeping all verbose JSON | Prevents context window overflow on long investigations |
| **Architecture facts in system prompt** | Already in plan above — key facts (replication=3, quorum=2, WAL auto-recovery) pre-loaded so LLM never has to look them up | Eliminates unnecessary observe calls |

---

## 3. Dynamic Action Expiry (Per-Task TTL)

### Current State — What's Wrong

All proposals expire at exactly 30 minutes regardless of:
- How urgent the situation is (critical alert vs routine suggestion)
- How long the action stays safe/valid
- Whether the system state it was based on has already changed

A "restart node-2" proposal generated during an active quorum failure should expire in **5 minutes** — if you haven't acted in 5 minutes, the situation has changed. A "toggle tracing on" proposal is valid for hours.

### ✅ Recommendation: Risk-Based TTL Matrix

Define expiry at the proposal creation time based on two dimensions: **action type** and **trigger source**.

#### TTL Matrix

```python
# (action_type, trigger_source) → expiry_seconds
ACTION_EXPIRY = {
    # Critical remediation — short window, situation is evolving
    ("restart_container",       "alert"):        5   * 60,   # 5 min
    ("restart_container",       "health_check"): 10  * 60,   # 10 min
    ("restart_container",       "chat"):         15  * 60,   # 15 min

    ("deregister_dead_node",    "alert"):        10  * 60,   # 10 min
    ("deregister_dead_node",    "health_check"): 20  * 60,   # 20 min
    ("deregister_dead_node",    "chat"):         30  * 60,   # 30 min

    ("force_swim_rejoin",       "alert"):        10  * 60,
    ("force_swim_rejoin",       "health_check"): 20  * 60,
    ("force_swim_rejoin",       "chat"):         30  * 60,

    # Medium risk — moderate window
    ("trigger_rebalance",       "alert"):        15  * 60,
    ("trigger_rebalance",       "health_check"): 30  * 60,
    ("trigger_rebalance",       "chat"):         60  * 60,   # 1 hour

    # Low risk — longer window
    ("control_rebalance",       "alert"):        15  * 60,
    ("control_rebalance",       "health_check"): 60  * 60,
    ("control_rebalance",       "chat"):         60  * 60,

    ("adjust_rebalance_throttle","alert"):       30  * 60,
    ("adjust_rebalance_throttle","health_check"):60  * 60,
    ("adjust_rebalance_throttle","chat"):        2 * 60 * 60, # 2 hours

    # Config changes — valid until manually reversed
    ("toggle_tracing",          "alert"):        60  * 60,
    ("toggle_tracing",          "health_check"): 4 * 60 * 60,
    ("toggle_tracing",          "chat"):         8 * 60 * 60, # 8 hours

    ("update_lb_config",        "chat"):         4 * 60 * 60,
    ("update_cache_node_config", "chat"):        4 * 60 * 60,
    ("update_eviction_policy",  "chat"):         4 * 60 * 60,
    ("update_default_ttl",      "chat"):         4 * 60 * 60,

    # Azure VM actions — lowest TTL always (highest blast radius)
    ("start_azure_vm",          "alert"):        5 * 60,
    ("start_azure_vm",          "chat"):         10 * 60,
    ("stop_azure_vm",           "alert"):        5 * 60,
    ("stop_azure_vm",           "chat"):         10 * 60,
}

DEFAULT_EXPIRY_SEC = 30 * 60  # fallback for unlisted combinations
```

#### Implementation Change in agent.py

```python
def _get_expiry_sec(tool_name: str, source: str) -> int:
    return ACTION_EXPIRY.get(
        (tool_name, source),
        ACTION_EXPIRY.get((tool_name, "chat"), DEFAULT_EXPIRY_SEC)
    )

# When creating a proposal:
proposal = {
    "id": proposal_id,
    "tool": fn_name,
    "args": fn_args,
    "result": result,
    "created_at": datetime.now(timezone.utc).isoformat(),
    "expires_at": (datetime.now(timezone.utc) + timedelta(seconds=_get_expiry_sec(fn_name, source))).isoformat(),
    "expiry_sec": _get_expiry_sec(fn_name, source),   # display in UI
    "status": "pending",
    "source": source,
}
```

#### What the operator sees in the Web UI

Each proposal card shows:
- **Expires in:** `4m 23s` (live countdown, red when < 2 min)
- **Why this TTL:** "Critical restart action from alert — expires in 5 min as system state is evolving"

When checking expiry in `approve_proposal`:

```python
expires_at = datetime.fromisoformat(proposal["expires_at"])
if datetime.now(timezone.utc) > expires_at:
    proposal["status"] = "expired"
    pending_proposals.pop(proposal_id, None)
    return JSONResponse(400, {"error": "Proposal expired", "expired_at": proposal["expires_at"]})
```

---

## 4. Post-Action Verification

### Current State — What's Missing

The plan explicitly requires this in Section 7:

```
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

`agent.py`'s `_execute_action()` currently fires the action and returns immediately. No re-observation happens.

### ✅ Recommendation: Async Background Verification Task

After `approve_proposal` executes the action, it schedules a background verification task to run after a configurable delay (default 60s). The task re-runs a focused observation and updates the action history entry with a `verification` field.

#### Implementation

```python
# Verification delay by action type (seconds)
VERIFICATION_DELAY = {
    "restart_container":     60,   # node needs time to restart + rejoin SWIM
    "deregister_dead_node":  30,   # SR + MQTT propagation is fast
    "force_swim_rejoin":     45,   # 2-3 SWIM probe cycles
    "trigger_rebalance":     120,  # rebalance takes time to show progress
    "control_rebalance":     20,
    "adjust_rebalance_throttle": 30,
    "toggle_tracing":        10,
    "start_azure_vm":        180,  # VM boot + Spring startup
    "stop_azure_vm":         60,
}

async def _verify_action(proposal: dict, action_record: dict):
    """Background task: wait then re-observe to confirm action resolved the issue."""
    tool_name = proposal["tool"]
    delay = VERIFICATION_DELAY.get(tool_name, 60)
    
    await asyncio.sleep(delay)
    
    verify_prompt = _build_verification_prompt(proposal)
    result = await _run_agent_loop(
        verify_prompt,
        use_act_tools=False,   # OBSERVE ONLY — no new actions during verification
        source="verification",
    )
    
    verification = {
        "checked_at": datetime.now(timezone.utc).isoformat(),
        "delay_sec": delay,
        "outcome": result["answer"],
        "tool_calls": result["tool_calls"],
        "resolved": _classify_resolution(result["answer"]),  # True/False/Unknown
    }
    
    # Update the action history record in-place
    action_record["verification"] = verification
    # Optionally: if not resolved, surface a new investigation prompt


def _build_verification_prompt(proposal: dict) -> str:
    """Build a focused verification prompt based on what action was taken."""
    tool = proposal["tool"]
    args = proposal["args"]
    
    if tool == "restart_container":
        container = args.get("container", "unknown")
        return (
            f"I just restarted container '{container}'. "
            f"Verify: (1) is the container healthy? (2) did it rejoin SWIM? "
            f"(3) is it registered with SR and on LB ring? (4) are SLOs recovering? "
            f"Report: RESOLVED / PARTIAL / NOT_RESOLVED with evidence."
        )
    if tool == "deregister_dead_node":
        node = args.get("node_id", "unknown")
        return (
            f"I just deregistered dead node '{node}' from Service Registry. "
            f"Verify: (1) node absent from SR? (2) node absent from LB ring? "
            f"(3) error rate recovering? Report: RESOLVED / PARTIAL / NOT_RESOLVED."
        )
    if tool == "trigger_rebalance":
        return (
            "I just triggered a rebalance. "
            "Verify: (1) rebalance status is IN_PROGRESS? (2) no latency spike? "
            "Report: RESOLVED / IN_PROGRESS / FAILED."
        )
    # Generic fallback
    return (
        f"I just executed {tool} with args {args}. "
        "Check system health: SLOs, node count, recent errors. "
        "Report: RESOLVED / PARTIAL / NOT_RESOLVED with evidence."
    )


def _classify_resolution(answer: str) -> str:
    answer_upper = answer.upper()
    if "NOT_RESOLVED" in answer_upper or "FAILED" in answer_upper:
        return "NOT_RESOLVED"
    if "PARTIAL" in answer_upper:
        return "PARTIAL"
    if "RESOLVED" in answer_upper or "IN_PROGRESS" in answer_upper:
        return "RESOLVED"
    return "UNKNOWN"
```

#### Approval endpoint change

```python
@app.post("/agent/approve/{proposal_id}")
async def approve_proposal(proposal_id: str, background_tasks: BackgroundTasks):
    # ... existing approval + execution logic ...
    
    exec_result = await _execute_action(proposal)
    action_record = {**proposal, **exec_result, "verification": None}
    action_history.insert(0, action_record)
    
    # Schedule background verification
    background_tasks.add_task(_verify_action, proposal, action_record)
    
    return {"status": "executed", "result": exec_result,
            "verification": f"Scheduled in {VERIFICATION_DELAY.get(proposal['tool'], 60)}s"}
```

#### What the Web UI shows in action history

```
✅ restart_container (cache-node-2)  — executed 14:32:05
   Verification (60s later):
   ✅ RESOLVED — Node rejoined SWIM (3 members). SR registered. LB ring has 3 nodes. P99 read 48ms (was 340ms).
```

---

## 5. Azure Tools Clarity

### Current State — What's Inconsistent

The plan says Azure VM actions are **Phase 5 only** and excluded from Phases 1–4. But both `mcp-observe` and `mcp-act` already have Azure tools implemented:

- `mcp-observe`: Tools 17–21 are all Azure VM read/start/stop tools — already live
- `mcp-act`: Tools 13–14 are `start_azure_vm` / `stop_azure_vm` — gated by `AZURE_VM_ACTIONS_ENABLED`
- Both have `RebalanceVM` in their VM name maps — which the plan explicitly says doesn't exist

Additionally, `mcp-act`'s rebalance tools call `REBALANCE_URL` defaulting to `localhost:8085` — but the plan says rebalance is embedded in the Load Balancer at `:8080`, not a separate service.

### ✅ What to fix in each module

#### Fix 1 — `mcp-observe`: Move Azure tools to a separate `azure_tools.py` file, guard with `AZURE_TOOLS_ENABLED`

```python
# observe/azure_tools.py
AZURE_TOOLS_ENABLED = os.getenv("AZURE_TOOLS_ENABLED", "false").lower() == "true"

if AZURE_TOOLS_ENABLED:
    @mcp.tool()
    async def get_azure_vm_status(...): ...
    # etc.
```

This keeps the local dev experience clean (no `az` CLI required just to run `mcp-observe`).

#### Fix 2 — Remove `RebalanceVM` from both VM name maps

The plan is clear: no `RebalanceVM`. Rebalancing is coordinated by `LoadBalancerVM1`.
Remove it from `_default_vm_names` in both `mcp-observe/server.py` and `mcp-act/server.py`.

#### Fix 3 — `mcp-act`: Fix rebalance URLs to point at Load Balancer

```python
# WRONG (current):
REBALANCE_URL = _resolve(_args.rebalance_url, "REBALANCE_URL", "http://localhost:8085")
url = f"{REBALANCE_URL}/internal/rebalance/start"

# CORRECT:
# All rebalance endpoints live on the Load Balancer (:8080)
url = f"{LB_URL}/internal/rebalance/start"
```

Remove `--rebalance-url` CLI arg and `REBALANCE_URL` env var. Always use `LB_URL` for rebalance endpoints.

#### Azure tool availability by phase

| Phase | `mcp-observe` Azure tools | `mcp-act` Azure VM tools |
|-------|--------------------------|--------------------------|
| 1–4 (local Docker Compose) | `AZURE_TOOLS_ENABLED=false` (default) — not registered | `AZURE_VM_ACTIONS_ENABLED=false` (default) — tools registered but return "disabled" |
| 5 (Azure OpsAgentVM) | `AZURE_TOOLS_ENABLED=true` | `AZURE_VM_ACTIONS_ENABLED=true` |

The local development flow never needs `az` CLI. Azure mode is explicitly opted-in.

#### Verification tool for Azure containers (Phase 5)

When `DEPLOY_MODE=azure`, the `restart_container` tool uses `az vm run-command invoke`. Verification should also be Azure-aware — after a container restart on a remote VM, `actuator/health` is the right check, not SWIM (which takes longer). The `_build_verification_prompt()` function in Enhancement 4 should pass the deploy mode as context.

---

## 6. Model Switching

### Current State — What's Implemented

`agent.py` already has model switching:
- `GET /agent/models` — list available models from current provider
- `PUT /agent/model` — switch active model at runtime

But there are limitations:
1. **Provider switching is not supported** — you can change the model within the current provider, but not switch from `epam-dial` to `groq` at runtime
2. **No UI** — the dashboard has no model selector; operators must call the REST API directly
3. **No per-query model override** — all queries use the same active model
4. **No fallback on failure** — if the LLM call fails, it just returns an error; there's no automatic fallback to a cheaper/faster model

### ✅ Recommendation: Three improvements, one skip

#### Improvement A — Provider + Model switching (replace `PUT /agent/model`)

Extend the endpoint to accept both `provider` and `model_id`:

```python
class ModelSwitch(BaseModel):
    provider: str | None = None   # "epam-dial" | "groq" | "gemini" | "openai" — None = keep current
    model_id: str                 # model name within that provider

@app.put("/agent/model")
async def switch_model(body: ModelSwitch):
    global llm_provider, ARGS
    provider_name = body.provider or ARGS.llm_provider
    kw = cfg.provider_kwargs(provider_name)
    kw["model"] = body.model_id
    llm_provider = create_provider(provider_name, **kw)
    ARGS.llm_provider = provider_name
    return {"status": "switched", "provider": provider_name, "model": llm_provider.model_name}
```

#### Improvement B — Model selector in the Web UI

In `dashboard.html`, add a dropdown in the top-right corner:

```html
<!-- Provider + model selector in nav bar -->
<select id="providerSelect" onchange="switchModel()">
  <option value="epam-dial|gpt-4o">EPAM Dial — GPT-4o</option>
  <option value="epam-dial|gpt-4o-mini">EPAM Dial — GPT-4o-mini</option>
  <option value="groq|llama-3.3-70b-versatile">Groq — Llama 3.3 70B</option>
  <option value="groq|llama-3.1-8b-instant">Groq — Llama 3.1 8B (fast)</option>
</select>
```

On change: `PUT /agent/model` with the selected `provider|model`.

This is the most operator-visible improvement and costs ~20 lines of HTML/JS.

#### Improvement C — Per-query model override

Add an optional `model` field to `QueryRequest`:

```python
class QueryRequest(BaseModel):
    message: str
    model: str | None = None     # None = use active model
    provider: str | None = None  # None = use active provider
```

If `model` is set, the agent temporarily uses that model for this query only (creates a local provider instance, does not change the global active model). Useful for: "run this investigation with GPT-4o even though I've switched to Groq for routine checks."

#### Skip — Automatic fallback on LLM failure

The plan mentioned Ollama as a future fallback option. **Don't implement automatic LLM failover now.** Reasons:
- If EPAM Dial is down, the agent is paralyzed regardless — automatic failover to a weaker model would produce lower-quality investigations and potentially wrong action proposals
- Operators should be notified of the failure and decide whether to switch
- Add a health endpoint instead: `GET /agent/health` should include `llm_status: ok|error` based on a lightweight ping

---

## Implementation Priority & Sequencing

| # | Task | Effort | Value | Do This Phase |
|---|------|--------|-------|---------------|
| 4 | Post-action verification | Medium | 🔴 Critical — was in the plan, safety feature | **Now** |
| 2 | Enhanced system prompt + live context | Medium | 🔴 High — dramatically improves investigation quality | **Now** |
| 3 | Dynamic action expiry | Small | 🟠 Medium — improves safety for critical actions | **Now** |
| 5 | Azure tools fix (RebalanceVM, rebalance URL) | Small | 🟠 Medium — correctness fix | **Now** |
| 6B | Model selector in Web UI | Small | 🟡 Low-medium — quality of life | **Now** |
| 6A | Provider + model switching endpoint | Small | 🟡 Low-medium — already partially done | **Now** |
| 1 | Combine into single module | Large | 🟡 Medium — deployment convenience | **Next sprint** |
| 6C | Per-query model override | Medium | 🟢 Low — nice to have | **Backlog** |

### Key principle for ordering

Enhancements 2 and 4 directly fix the two biggest gaps identified in the previous audit:
- Enhancement 2 fixes the static/minimal system prompt
- Enhancement 4 fills in the missing post-action verification loop

These should be done together since they both modify `agent.py`'s core loop.

Enhancement 1 (combining modules) is deliberately last because:
- It requires restructuring the file system
- It's a refactor, not a feature — doesn't change behavior for operators
- Better to do it after the agent logic is stable

---

## File Change Summary

| File | Changes |
|------|---------|
| `ops-agent/agent.py` | Live context injection, trigger-specific prompts, dynamic expiry, post-action verification, provider+model switching |
| `ops-agent/config.py` | Add `azure_tools_enabled`, `verification_enabled` flags |
| `mcp-act/server.py` | Remove `REBALANCE_URL`, point all rebalance endpoints to `LB_URL`; remove `RebalanceVM` from VM map |
| `mcp-observe/server.py` | Guard Azure tools behind `AZURE_TOOLS_ENABLED`; remove `RebalanceVM` from VM map |
| `ops-agent/templates/dashboard.html` | Add model/provider selector dropdown, show expiry countdown on proposals, show verification result in history |
| `docker-compose.yml` | Add `AZURE_TOOLS_ENABLED=false` env to both MCP services (explicit default) |

