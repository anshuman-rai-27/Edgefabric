# Ops-Agent: Complete Flow Reference

> End-to-end Mermaid diagrams for every execution path — from Alertmanager webhook to executed action, verification, and escalation.

---

## Table of Contents

1. [System Architecture](#1-system-architecture)
2. [Alertmanager Webhook Flow](#2-alertmanager-webhook-flow)
3. [Periodic Health Check Flow](#3-periodic-health-check-flow)
4. [Chat / Manual Query Flow](#4-chat--manual-query-flow)
5. [LLM Agent Loop — _run_agent_loop](#5-llm-agent-loop--_run_agent_loop)
6. [Tool Narrowing by Alert Type](#6-tool-narrowing-by-alert-type)
7. [Cooldown 3-Tier Deduplication](#7-cooldown-3-tier-deduplication)
8. [Proposal Approval and WAL Guard](#8-proposal-approval-and-wal-guard)
9. [Post-Approval Verification Flow](#9-post-approval-verification-flow)
10. [Trigger Rules Reference](#10-trigger-rules-reference)

---

## 1. System Architecture

All three entry points (Alertmanager, scheduler, UI) feed into the same `_run_agent_loop` engine.
MCP Observe is read-only; MCP Act is called with `dry_run=True` during the loop (proposals only) and `dry_run=False` only on explicit human approval.

```mermaid
graph TB
    subgraph Sources["Entry Points"]
        AM["Alertmanager\nPOST /agent/alert"]
        SCHED["APScheduler\nevery monitor_interval min"]
        UI["Dashboard UI\nHTTP + SSE"]
    end

    subgraph OpsAgent["ops-agent  (FastAPI :8100)"]
        direction TB
        AGENT["agent.py\nHTTP endpoints"]
        HEALTH["health.py\nperiodic_health_check\n_evaluate_cooldown\n_apply_escalation"]
        LOOP["loop.py\n_run_agent_loop\nproposal dedup"]
        PROPS["proposals.py\n_check_wal_before_restart\n_execute_action\n_verify_action"]
        TOOLS["tools.py\n_filter_tools_for_source\nALERT_TYPE_TOOL_SETS"]
        RULES["rules.py\n12 TRIGGER_RULES"]
        STATE[("state.py\npending_proposals\nhealth_reports\naction_history\nquery_history")]
    end

    subgraph MCPObserve["mcp-observe  (:8200)"]
        OBS["28 observe tools\nget_system_overview\nquery_prometheus\nget_swim_health\nget_cache_capacity\nget_mqtt_health\n+ 23 more"]
    end

    subgraph MCPAct["mcp-act  (:8300)"]
        ACT["21 act tools\nrestart_container\ntrigger_rebalance\ndrain_node\nflush_expired_ttl\n+ 17 more"]
    end

    subgraph Atlas["Atlas Cluster"]
        LB["load-balancer :8080"]
        SR["service-registry :8090"]
        CN["cache-nodes :8081-8083"]
        DOCKER["Docker daemon"]
        AZURE["Azure VMs"]
    end

    AM -->|webhook| AGENT
    SCHED -->|tick| HEALTH
    UI -->|query / approve / reject| AGENT
    HEALTH --> LOOP
    AGENT --> LOOP
    LOOP --> TOOLS
    LOOP -->|"call_tool (read)"| MCPObserve
    LOOP -->|"call_tool dry_run=True (propose)"| MCPAct
    PROPS -->|"call_tool dry_run=False (execute)"| MCPAct
    RULES --> HEALTH
    AGENT --> PROPS
    LOOP --> STATE
    PROPS --> STATE
    MCPObserve --> Atlas
    MCPAct --> LB
    MCPAct --> SR
    MCPAct --> CN
    MCPAct --> DOCKER
    MCPAct --> AZURE
```

---

## 2. Alertmanager Webhook Flow

Alertmanager fires when a Prometheus alert rule crosses its threshold.
The agent returns `202` immediately and processes the alert asynchronously.

```mermaid
flowchart TD
    A["Prometheus alert rule fires\ne.g. SLO_AvailabilityFastBurn\nalert_type label = latency_breach"] --> B["POST /agent/alert\nbody: alerts list + commonLabels"]
    B --> C["Return HTTP 202 immediately\n(non-blocking)"]
    B --> D["BackgroundTask:\n_process_alert(req)"]

    D --> E["Build alert_desc\nfrom req.alerts first 3 or commonLabels"]
    E --> F["Extract alert_name\nalerts.alertname\n→ commonLabels.alertname"]
    F --> G["Extract target\nalerts.labels.target\n→ .instance → commonLabels.target\n→ commonLabels.instance → unknown"]

    G --> H["_evaluate_cooldown(alert_name, target)\nsee Diagram 7 for detail"]

    H --> I{cooldown.skip == True?}
    I -->|Yes| J["log: alert:cooldown SKIPPED\nreturn — no LLM call made"]

    I -->|No| K["Extract alert_type\nfrom alert_type label\nor commonLabels.alert_type"]

    K --> L["escalation_level =\nmin( len(cooldown_history) // 2,  3 )"]
    L --> M["_apply_escalation(alert_type, escalation_level)"]

    M --> N{escalation_level value}
    N -->|"0 — first or second fire"| O["mode: observe_only\nalert_type: preserved\ntool narrowing active"]
    N -->|"1 — third fire"| P["mode: observe_and_act\nalert_type: preserved\nact tools unlocked"]
    N -->|"2 — fifth fire"| Q["mode: observe_and_act\nauto_approve: True\nrisk_limit: MINIMAL + LOW"]
    N -->|"3+ — chronic alert"| R["mode: observe_and_act_extended\nalert_type: None (no filtering)\nnotify_operator: True\nall tools available"]

    O --> S["_run_agent_loop\nsource=alert\nalert_type from escalation_config\nsee Diagram 5"]
    P --> S
    Q --> S
    R --> S

    S --> T["Insert result entry\nto query_history\ncapped at 100"]
```

---

## 3. Periodic Health Check Flow

The scheduler fires every `monitor_interval` minutes (default from config).
A HealthSnapshot gate prevents redundant LLM calls when the cluster state has not changed.
The new **pending-proposal guard** prevents force-checks from generating duplicate proposals.

```mermaid
flowchart TD
    A["APScheduler tick\nevery monitor_interval min\n+ immediate task at startup after 5s"] --> B["periodic_health_check()"]

    B --> C["_health_check_cycle_count++"]
    C --> D{"Any pending proposals\nin pending_proposals?"}

    D -->|"Yes — has_pending = True"| E["force_check = False\nrespect snapshot gate\n(human decision pending)"]
    D -->|"No — has_pending = False"| F{"cycle_count % 3 == 0?"}

    F -->|Yes| G["force_check = True\nbypass snapshot gate\nensure sustained issues are caught"]
    F -->|No| H["force_check = False"]

    E --> I
    G --> I
    H --> I

    I["call get_system_overview\nvia MCP Observe SSE"] --> J{"MCP Observe\nreachable?"}
    J -->|No| K["log WARNING\noverview = empty dict\ncontinue with empty state"]
    J -->|Yes| L["Parse overview JSON\nextract summary, error_counts, rebalance"]
    K --> M
    L --> M

    M["Build HealthSnapshot\nslo_pass = overall_slo_status == HEALTHY\nswim_suspicions = swim_suspicion_count\ndrift = ring_registry_drift\ntotal_errors = sum services error_count\nrebalance_active = status not in IDLE,error"] --> N{"current_snapshot ==\n_last_health_snapshot\nAND NOT force_check?"}

    N -->|"Yes — no change"| O["log: health_check no change detected\nreturn — LLM call skipped"]
    N -->|"No — state changed or forced"| P["_last_health_snapshot = current"]

    P --> Q["Evaluate all 12 TRIGGER_RULES\ncall each rule_fn(overview)\ncollect non-None TriggerEvents"]

    Q --> R{"Any rules fired?"}

    R -->|Yes| S["Sort fired_events by severity\ncritical=1, warning=2\ntop_event = min by severity_order"]
    R -->|No| T["triggered_alert_type = None"]

    S --> U["triggered_alert_type =\ntop_event.alert_type"]

    T --> V["user_msg =\nRun the routine health check now."]
    U --> W["user_msg =\nRun the routine health check now.\nTriggered by rule(s): rule_names"]

    V --> X["_run_agent_loop\nsource=health_check\nalert_type=triggered_alert_type\nsee Diagram 5"]
    W --> X

    X --> Y["Build report dict\nid, timestamp, summary, tool_calls\nproposals list, triggered_by, alert_type"]
    Y --> Z["Insert to health_reports\ncapped at 50 entries"]
```

---

## 4. Chat / Manual Query Flow

The UI streams the agent loop in real-time via SSE.
The same session_id is preserved across turns to maintain context.

```mermaid
flowchart TD
    A["User types message\nin Dashboard chat panel"] --> B["submitQuery()"]
    B --> C["source = chat\nsession_id = currentSessionId or null"]
    C --> D["EventSource:\nGET /agent/query/stream\n?message=...&session_id=...&source=chat"]

    D --> E["agent.py:\ncreate asyncio.Queue for SSE\nasyncio.create_task _run_agent_loop with queue\nstream queue events to response"]

    E --> F["SSE event stream opens\nbrowser EventSource listens"]

    F --> G{SSE event.type}

    G -->|"status"| H["Update spinner\ne.g. Connecting to MCP Observe...\nFetching live system context..."]
    G -->|"tool_call"| I["Add tool row to chat\nshow tool name + args + spinner"]
    G -->|"tool_result"| J["Update tool row\ngreen dot = success\nred dot = error"]
    G -->|"proposal"| K["Render inline proposal card\nYes / No buttons\nset 2-min auto-expire timer\n→ setTimeout 120s disables buttons"]
    G -->|"done"| L["Display final answer text\nStore session_id for next turn\nClose EventSource"]

    K --> M{User acts on proposal}
    M -->|"inlineYes(id)"| N["Disable other inline buttons\nPOST /agent/approve/id\nsee Diagram 8"]
    M -->|"inline No"| O["POST /agent/reject/id\nproposal removed"]
    M -->|"2-min timeout"| P["Buttons disabled\n(expired — use Proposals panel)"]

    subgraph Proposals["Proposals Panel (poll every 12s)"]
        Q["GET /agent/proposals\nreturns all pending proposals\nExpired ones swept out"]
        Q --> R["approve(id) button"]
        Q --> S["reject(id) button"]
        R -->|"POST /agent/approve/id"| N
        S -->|"POST /agent/reject/id"| O
    end
```

---

## 5. LLM Agent Loop — _run_agent_loop

Shared engine for all three entry points. Serialised by a `Semaphore(1)` so only one LLM call runs at a time.

```mermaid
flowchart TD
    A["_run_agent_loop\nuser_message, source, alert_type\nsession_id, use_act_tools, max_rounds"] --> B["emit: status — Connecting to MCP Observe"]

    B --> C["Connect MCP Observe\nSSETransport mcp_observe_url\nlist 28 observe tools"]

    C --> D{"use_act_tools?"}
    D -->|Yes| E["Connect MCP Act\nSSETransport mcp_act_url\nlist 21 act tools\non error: mcp_act = None"]
    D -->|No| F["act_tools = empty\nmcp_act = None\n(verification path)"]

    E --> G
    F --> G

    G["_filter_tools_for_source\nobserve_tools, act_tools\nsource, alert_type\nsee Diagram 6"] --> H["emit: status — Fetching live system context"]

    H --> I["_build_live_context\ncall quick observe tools\nfor upfront cluster snapshot"]

    I --> J["Build messages list:\nsystem_prompt\n+ prior session turns if session_id\n+ TRIGGER_PROMPTS source prefix\n+ live_context\n+ user_message"]

    J --> K["Tool Round Loop\nMAX_TOOL_ROUNDS = 8"]

    K --> L{"round_num >= 5?"}
    L -->|Yes| M["_compress_message_history\nkeep last 2 rounds\nreduce context size"]
    L -->|No| N
    M --> N

    N["async with _llm_semaphore:\nllm_provider.chat\ntools=tool_defs\ntemperature=0.3 max_tokens=4096"] --> O{"has_tool_calls\nin response?"}

    O -->|"No — final text answer"| P["Save turn to sessions\nsession_id\nemit: done with answer\nreturn result dict"]

    O -->|Yes| Q["For each tool_call tc\nin llm_response.tool_calls"]

    Q --> R["emit: tool_call\ntool=fn_name, args=fn_args, round"]

    R --> S{"Which server?"}
    S -->|"fn_name in act_tool_names\nAND mcp_act connected"| T["mcp_act.call_tool\nfn_name, fn_args\ndry_run=True enforced"]
    S -->|"fn_name in observe_tool_names"| U["mcp_observe.call_tool\nfn_name, fn_args"]
    S -->|"Unknown tool"| V["result = error: Unknown tool"]

    T --> W["emit: tool_result success/error"]
    U --> W
    V --> W

    W --> X{"fn_name in\nact_tool_names?"}
    X -->|No| Y["append tool_result to messages\nnext tool_call or next round"]

    X -->|Yes| Z{"dry_run=False\nin fn_args?"}
    Z -->|"Yes — LLM tried to\nbypass dry_run"| AA["log: proposal-blocked\nreason=llm-set-dry_run=False\nappend error result to messages"]

    Z -->|No| AB{"result_text\ncontains 'error'?"}
    AB -->|Yes| AC["log: proposal-blocked\nreason=act-tool-returned-error\nappend error result to messages"]

    AB -->|No| AD{"Scan pending_proposals:\nexisting with same tool+args\nstatus=pending?"}

    AD -->|"Yes — duplicate"| AE["DEDUP: reuse existing\nproposal_id\nlog: proposal-dedup id=...\nappend to proposals if missing"]

    AD -->|"No — new"| AF["proposal_id = uuid4 8-char\ncreate proposal dict\nid, tool, args, result\ncreated_at, status=pending, source\nstore in pending_proposals\nemit: proposal SSE event"]

    AE --> AG["Inject proposal_id\ninto result_text\nso LLM cites correct UUID"]
    AF --> AG

    AA --> Y
    AC --> Y
    AG --> Y
    Y --> Q

    K -->|"round == MAX_TOOL_ROUNDS"| AH["return max_rounds_msg\nwith all tool_calls and proposals collected"]
```

---

## 6. Tool Narrowing by Alert Type

Reduces token usage 78–92% by giving the LLM only the tools relevant to the active alert type.

```mermaid
flowchart TD
    A["_filter_tools_for_source\nobserve_tools list, act_tools list\nsource, alert_type"] --> B{"alert_type != None\nAND alert_type in\nALERT_TYPE_TOOL_SETS?"}

    B -->|"Yes — narrow mode"| C["obs_allow =\nALERT_TYPE_TOOL_SETS\nalert_type observe list\n\nact_allow =\nALERT_TYPE_TOOL_SETS\nalert_type act list"]

    C --> D["Filter observe_tools\nkeep only names in obs_allow\nlog WARNING for any missing"]
    D --> E["Filter act_tools\nkeep only names in act_allow\nlog WARNING for any missing"]
    E --> F["Return narrowed list\n78–92% token reduction\ne.g. 11 tools instead of 49"]

    B -->|"No — fallback mode"| G{"source ==\nhealthy_check?"}

    G -->|Yes| H["act_defs = HEALTH_CHECK_ACT_TOOLS only\nforce_swim_rejoin\nderegister_dead_node\nrestart_container"]
    G -->|"No: alert / chat / verification"| I["act_defs = all 21 act tools"]

    H --> J["Return all 28 observe\n+ 3 act tools"]
    I --> K["Return all 28 observe\n+ 21 act tools"]

    subgraph Mappings["ALERT_TYPE_TOOL_SETS — all 7 types"]
        direction TB
        CP["capacity_pressure\nObserve: get_cache_capacity, get_eviction_metrics,\nget_ttl_expiry_stats, get_cache_hit_rate_trend,\nget_node_memory_usage, get_system_overview, query_prometheus\nAct: flush_expired_ttl, set_cache_capacity_limit,\nrestart_container, drain_node"]

        SW["swim_failure\nObserve: get_swim_health, get_swim_event_logs,\nget_system_overview, get_recent_logs\nAct: restart_container, drain_node, update_lb_config"]

        LB2["latency_breach\nObserve: get_system_overview, query_prometheus, get_recent_logs,\nget_cache_hit_rate_trend, get_swim_health, get_node_call_latency\nAct: restart_container, update_lb_config, drain_node"]

        ND["node_drift\nObserve: get_swim_health, get_system_overview, get_recent_logs\nAct: update_lb_config, restart_container"]

        ES["error_spike\nObserve: get_system_overview, get_recent_logs, query_prometheus\nAct: restart_container, set_log_level"]

        MQ["mqtt_failure\nObserve: get_mqtt_health, get_recent_logs, get_swim_health\nAct: restart_container"]

        MP["memory_pressure\nObserve: get_node_memory_usage, get_system_overview, get_recent_logs\nAct: restart_container, set_log_level, drain_node"]
    end
```

---

## 7. Cooldown 3-Tier Deduplication

Prevents the same alert from triggering the LLM repeatedly within short windows.
All three tiers are evaluated on every alert call.

```mermaid
flowchart TD
    A["_evaluate_cooldown\nalert_name: str, target: str"] --> B["key = tuple(alert_name, target)\nhistory = alert_cooldowns.get(key, [])"]

    B --> C["Prune history:\nkeep only timestamps\nwithin last 30 minutes"]

    C --> D["recent_5m =\nall timestamps within last 5 min"]

    D --> E{"len(recent_5m) > 0?\nTIER 1 — 5-min silence window"}
    E -->|"Yes — fired recently"| F["return\nskip: True\nreason: cooldown_5min\nno LLM call — fully suppressed"]

    E -->|No| G["result = skip: False\nstart building output dict"]

    G --> H["recent_15m =\nall timestamps within last 15 min"]

    H --> I{"len(history) >= 4?\nTIER 3 — chronic alert\n5th+ fire total in 30 min"}

    I -->|"Yes — recurring problem"| J["result.auto_approve = True\nresult.risk_limit = MINIMAL, LOW\nlow-risk actions auto-approved\nno human click needed"]

    I -->|No| K

    J --> K{"len(recent_15m) >= 2?\nTIER 2 — escalating alert\n3rd+ fire in 15 min"}

    K -->|"Yes — worsening"| L["result.extended_toolset = True\nbroader observe + act set\nfor deeper investigation"]

    K -->|"No — Tier 0 first fire"| M["result unchanged\nstandard toolset\nproposal requires human approval"]

    L --> N["append datetime.now()\nto alert_cooldowns key\nsave updated history"]
    M --> N
    J --> N

    N --> O["return result\nskip: False\noptionally: auto_approve, risk_limit\nor extended_toolset"]
```

---

## 8. Proposal Approval and WAL Guard

Human approval triggers WAL safety check (for restart_container), real execution, and schedules background verification.

```mermaid
sequenceDiagram
    actor User
    participant UI as Dashboard UI
    participant Agent as agent.py
    participant Proposals as proposals.py
    participant MCPObs as MCP Observe
    participant MCPAct as MCP Act
    participant BG as BackgroundTask

    User->>UI: Click Approve (modal) or inlineYes

    UI->>UI: _waitWithCountdown(VERIFY_DELAY_SEC[tool])<br/>shows settling countdown in chat panel

    UI->>Agent: POST /agent/approve/{proposal_id}<br/>optional: ?force=true

    Agent->>Agent: Look up proposal in pending_proposals
    alt Proposal not found
        Agent-->>UI: 404 Not Found
    end

    Agent->>Agent: Check proposal status == pending
    alt Status != pending
        Agent-->>UI: 400 Already {status}
    end

    Agent->>Agent: Check age < PROPOSAL_EXPIRY_SEC (30 min)
    alt Expired
        Agent->>Agent: proposal.status = expired
        Agent-->>UI: 410 Proposal expired
    end

    alt tool == restart_container
        Agent->>Proposals: _check_wal_before_restart(proposal, force)
        Proposals->>MCPObs: get_wal_size(node=target_node)
        MCPObs-->>Proposals: wal_result nodes dict
        loop For each node in wal_result.nodes
            alt size_mb > 500 AND force == False
                Proposals-->>Agent: 409 JSONResponse<br/>blocked: true<br/>reason: WAL too large<br/>wal_size_mb, estimated_recovery_sec
                Agent-->>UI: 409 WAL Guard blocked
            else size_mb <= 500 OR force == true
                Note over Proposals: WAL check passes, continue
            end
        end
        alt MCP Observe unreachable
            Proposals-->>Agent: None (non-blocking — allow through)<br/>log WARNING
        end
    end

    Agent->>Proposals: _execute_action(proposal)
    Proposals->>Proposals: args = copy(proposal.args)<br/>args.dry_run = False
    Proposals->>MCPAct: call_tool(tool, args)
    MCPAct-->>Proposals: execution result
    alt result.status == error
        Proposals-->>Agent: raise RuntimeError
        Agent->>Agent: proposal.status = failed
        Agent-->>UI: 500 Execution failed
    end
    Proposals-->>Agent: {tool, args, result, executed_at}

    Agent->>Agent: Insert action_record to action_history
    Agent->>Agent: Delete proposal from pending_proposals
    Agent->>BG: schedule _verify_action(proposal, action_record)<br/>see Diagram 9
    Agent-->>UI: 200 {status: executed, result, verification: Scheduled in Xs}

    UI->>UI: showToast success
    UI->>UI: await _waitWithCountdown(VERIFY_DELAY_SEC[tool])<br/>countdown in chat panel

    UI->>Agent: GET /agent/query/stream<br/>?source=verification&message=...&session_id=...
    Note over Agent: use_act = (source != verification) = False<br/>LLM gets observe tools only
    Agent-->>UI: SSE stream of verification result
    UI->>UI: Display verification answer in chat
```

---

## 9. Post-Approval Verification Flow

Runs as a `BackgroundTask` concurrently with the HTTP response.
Sleeps for `VERIFICATION_DELAY[tool]` seconds so the cluster has time to settle before checking.

```mermaid
flowchart TD
    A["BackgroundTask:\n_verify_action(proposal, action_record)"] --> B["delay = VERIFICATION_DELAY.get(tool, 60)\nsee table below for values"]

    B --> C["Set action_record.verification =\nstatus: pending\nscheduled_in_sec: delay\nscheduled_at: now"]

    C --> D["await asyncio.sleep(delay)\ncluster settles during this window"]

    D --> E["_build_verification_prompt(proposal)\nbuilds tool-specific verification instructions"]

    E --> F{"tool type"}

    F -->|"restart_container\nor start_container\n(delay=15s)"| G["Check:\nactuator /health returns UP\nSWIM: node rejoined as ALIVE\nSR + LB ring: node registered\nSLOs: recovering\nPARTIAL: container UP but SWIM still rejoining"]

    F -->|"stop_container\n(delay=45s)"| H["Check:\nactuator DOWN or UNREACHABLE\nSWIM: node LEFT or DEAD\nremoved from LB ring and SR\nPARTIAL: DOWN but gossip still propagating"]

    F -->|"deregister_dead_node\n(delay=25s)"| I["Check:\nnode absent from SR\nnode absent from LB ring\nerror_rate < 1%"]

    F -->|"force_swim_rejoin\n(delay=35s)"| J["Check:\nnode ALIVE in SWIM\nsuspicion timers cleared\nback on LB ring and SR"]

    F -->|"trigger_rebalance\n(delay=120s)"| K["Check:\nrebalance status IN_PROGRESS or COMPLETED\nno latency spike introduced\nkey distribution improving"]

    F -->|"default\n(drain_node 90s, warm_node 120s\nflush_expired_ttl 30s etc.)"| L["Check:\noverall SLO status\nnode count stable\nerror rate within bounds\nno recent error spikes"]

    G --> M
    H --> M
    I --> M
    J --> M
    K --> M
    L --> M

    M["_run_agent_loop\nsource=verification\nuse_act_tools=False\nmax_rounds=3\nobserve tools only"] --> N["_classify_resolution(answer)\nkeyword scan of LLM answer text"]

    N --> O{"Keywords present?"}
    O -->|"NOT_RESOLVED or FAILED\nin answer"| P["resolved = NOT_RESOLVED"]
    O -->|"IN_PROGRESS\nin answer"| Q["resolved = IN_PROGRESS"]
    O -->|"PARTIAL\nin answer"| R["resolved = PARTIAL"]
    O -->|"RESOLVED\nin answer"| S["resolved = RESOLVED"]
    O -->|"no keyword match"| T["resolved = UNKNOWN"]

    P --> U["Update action_record.verification:\nstatus: completed\nresolved: value\noutcome: answer text\ntool_calls: list\nchecked_at: now\ndelay_sec: delay"]
    Q --> U
    R --> U
    S --> U
    T --> U

    U --> V{"resolved ==\nNOT_RESOLVED?"}

    V -->|"No — done"| W["action_record updated\nUI reads result on next GET /agent/history poll\nstatus: verified_resolved or verified_unresolved"]

    V -->|"Yes — action failed to fix issue"| X["escalation_level = 1\nset on action_record"]
    X --> Y["asyncio.create_task\nperiodic_health_check()\nimmediate re-evaluation\nalert_cooldowns already has history\nso escalation_level will increase on next fire"]

    subgraph DELAYS["VERIFICATION_DELAY values (seconds)"]
        direction LR
        DL["restart_container: 15\nstart_container: 15\nstop_container: 45\nderegister_dead_node: 25\nforce_swim_rejoin: 35\ntrigger_rebalance: 120\ncontrol_rebalance: 20\nadjust_rebalance_throttle: 25\ntoggle_tracing: 10\nupdate_lb_config: 15\nupdate_cache_node_config: 15\nupdate_eviction_policy: 15\nupdate_default_ttl: 15\nstart_azure_vm: 180\nstop_azure_vm: 60\nflush_expired_ttl: 30\ndrain_node: 90\nwarm_node: 120\nset_cache_capacity_limit: 15\nset_log_level: 10\ndefault: 60"]
    end
```

---

## 10. Trigger Rules Reference

All 12 rules are evaluated against the raw `get_system_overview` response dict on every health check cycle.
The highest-severity fired event's `alert_type` is passed to `_filter_tools_for_source` for tool narrowing.

```mermaid
flowchart LR
    OV["get_system_overview\nraw dict"] --> EVAL["Evaluate all 12 rules\ncollect TriggerEvents"]

    EVAL --> R1["rule_slo_breach\nalert_type: latency_breach\nseverity: CRITICAL\nFires when: summary.overall_slo_status != HEALTHY"]
    EVAL --> R2["rule_swim_suspicion\nalert_type: swim_failure\nseverity: warning\nFires when: summary.swim_suspicion_count > 0"]
    EVAL --> R3["rule_node_drift\nalert_type: node_drift\nseverity: warning\nFires when: summary.ring_registry_drift == True"]
    EVAL --> R4["rule_error_spike\nalert_type: error_spike\nseverity: warning\nFires when: sum(error_counts.services.error_count) > 50"]
    EVAL --> R5["rule_capacity_pressure\nalert_type: capacity_pressure\nseverity: warning\nFires when: any node fill_pct >= 85%"]
    EVAL --> R6["rule_eviction_spike\nalert_type: capacity_pressure\nseverity: warning\nFires when: any eviction_ratio > 0.1"]
    EVAL --> R7["rule_ttl_stall\nalert_type: capacity_pressure\nseverity: warning\nFires when: stale_entry_estimate > 500\nAND expiry_rate < 0.01"]
    EVAL --> R8["rule_hit_rate_degradation\nalert_type: capacity_pressure\nseverity: warning\nFires when: cache_hit_rate_trend == degrading"]
    EVAL --> R9["rule_mqtt_failure\nalert_type: mqtt_failure\nseverity: CRITICAL\nFires when: tcp_connected == False\nOR subscriber_active == False"]
    EVAL --> R10["rule_memory_pressure\nalert_type: memory_pressure\nseverity: warning\nFires when: any heap_used_pct > 85%"]
    EVAL --> R11["rule_wal_growth\nalert_type: swim_failure\nseverity: warning\nFires when: any WAL size_mb > 200"]
    EVAL --> R12["rule_rebalance_stall\nalert_type: latency_breach\nseverity: warning\nFires when: rebalance active\nAND elapsed > 300s"]

    R1 --> SEL["Select top event\nby severity\ncritical first"]
    R2 --> SEL
    R3 --> SEL
    R4 --> SEL
    R5 --> SEL
    R6 --> SEL
    R7 --> SEL
    R8 --> SEL
    R9 --> SEL
    R10 --> SEL
    R11 --> SEL
    R12 --> SEL

    SEL --> AT["triggered_alert_type\npassed to _run_agent_loop\nfor tool narrowing"]
```

---

## End-to-End: Alertmanager to Resolved

Complete happy-path trace from a Prometheus alert through to a verified fix.

```mermaid
sequenceDiagram
    participant Prom as Prometheus
    participant AM as Alertmanager
    participant Agent as ops-agent
    participant LLM as LLM Provider
    participant MCPObs as MCP Observe
    participant MCPAct as MCP Act
    participant Atlas as Atlas Cluster
    participant User as Human Operator

    Prom->>AM: SLO_AvailabilityFastBurn fires<br/>alert_type=latency_breach
    AM->>Agent: POST /agent/alert  [202 returned immediately]

    Note over Agent: _evaluate_cooldown → first fire → skip=False
    Note over Agent: _apply_escalation level=0 → observe_and_act

    Agent->>MCPObs: get_system_overview
    MCPObs-->>Agent: cluster snapshot

    Note over Agent: _filter_tools_for_source<br/>alert_type=latency_breach<br/>→ 9 tools instead of 49

    Agent->>LLM: chat(messages, tools=9 tools)
    LLM->>MCPObs: get_swim_health()
    MCPObs-->>LLM: cache-node-2 SUSPECT
    LLM->>MCPObs: get_node_call_latency()
    MCPObs-->>LLM: cache-node-2 p99=3400ms
    LLM->>MCPAct: restart_container(container=cache-node-2, dry_run=True)
    MCPAct-->>LLM: proposal dry-run result

    Note over Agent: Dedup check: no existing pending proposal<br/>Create proposal id=a3f7b1c2

    Agent->>User: Proposal: restart_container cache-node-2<br/>(via Dashboard / alert channel)

    User->>Agent: POST /agent/approve/a3f7b1c2

    Note over Agent: _check_wal_before_restart → WAL 42MB < 500MB → pass

    Agent->>MCPAct: restart_container(container=cache-node-2, dry_run=False)
    MCPAct->>Atlas: Docker restart cache-node-2
    Atlas-->>MCPAct: 200 OK
    MCPAct-->>Agent: status=executed

    Agent->>Agent: Schedule _verify_action in 15s

    Note over Agent: await asyncio.sleep(15)

    Agent->>MCPObs: get_swim_health()
    MCPObs-->>Agent: cache-node-2 ALIVE
    Agent->>MCPObs: get_service_health()
    MCPObs-->>Agent: all nodes healthy

    Note over Agent: _classify_resolution → RESOLVED

    Agent->>Agent: action_record.verification.resolved = RESOLVED
    Note over Prom: SLO recovers → Alertmanager sends resolved webhook
```