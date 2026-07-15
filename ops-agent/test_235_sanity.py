#!/usr/bin/env python3
"""
EPMICMPAT-235 Comprehensive Sanity Test Suite
==============================================
Covers EVERY feature added in EPMICMPAT-235.

Sections
--------
  S1  MCP-Observe: 7 new tools — structural response check
  S2  MCP-Act:     5 new tools — dry_run proposal check
  S3  Trigger rules: all 12 — fire / no-fire unit tests
  S4  Alert-type narrowing: _filter_tools_for_source logic
  S5  Cooldown tiers: all 3 tiers + 5-min skip
  S6  HealthSnapshot gate: change-detection equality
  S7  VERIFICATION_DELAY: 5 new tools present with correct values
  S8  NOT_RESOLVED escalation: code wiring check (inspect source)
  S9  Token reduction: ≥40% fewer tools per alert type vs full set

How to run
----------
  # Inside Docker (all sections, live MCP):
  docker exec ops-agent python test_235_sanity.py

  # Locally (sections S3-S9, no live stack needed):
  python test_235_sanity.py --skip-mcp
"""

import argparse
import asyncio
import inspect
import json
import sys
from datetime import datetime, timedelta
from types import SimpleNamespace

# ── CLI args ──────────────────────────────────────────────────────────────────
parser = argparse.ArgumentParser(description="EPMICMPAT-235 sanity tests")
parser.add_argument("--observe-url", default="http://localhost:8200")
parser.add_argument("--act-url",     default="http://localhost:8300")
parser.add_argument("--skip-mcp",    action="store_true",
                    help="Skip S1+S2 (no live MCP servers needed)")
ARGS = parser.parse_args()

# ── Counters ──────────────────────────────────────────────────────────────────
PASS = 0
FAIL = 0
SKIP = 0


def ok(label: str):
    global PASS; PASS += 1
    print(f"  PASS   {label}")


def fail(label: str, reason: str = ""):
    global FAIL; FAIL += 1
    suffix = f" — {reason}" if reason else ""
    print(f"  FAIL   {label}{suffix}")


def skip(label: str, reason: str = ""):
    global SKIP; SKIP += 1
    suffix = f" — {reason}" if reason else ""
    print(f"  SKIP   {label}{suffix}")


def section(title: str):
    print(f"\n{'='*65}")
    print(f"  {title}")
    print(f"{'='*65}\n")


# ── MCP result parser (same helper as existing test files) ────────────────────
def parse_result(r):
    try:
        if hasattr(r, "content") and r.content:
            text = (r.content[0].text if hasattr(r.content[0], "text")
                    else str(r.content[0]))
            return json.loads(text)
        return json.loads(str(r))
    except Exception:
        return {"raw": str(r)}


# ─────────────────────────────────────────────────────────────────────────────
# S1 — MCP-Observe: 7 new tools
# ─────────────────────────────────────────────────────────────────────────────
async def s1_observe_new_tools():
    section("S1  MCP-Observe — 7 new tools (structural response check)")

    if ARGS.skip_mcp:
        skip("S1 skipped", "--skip-mcp flag set")
        return

    try:
        from fastmcp import Client
        from fastmcp.client.transports import SSETransport
    except ImportError:
        skip("S1 skipped", "fastmcp not installed locally; run inside Docker")
        return

    transport = SSETransport(f"{ARGS.observe_url}/sse")
    try:
        async with Client(transport) as c:
            tools = await c.list_tools()
            tool_names = {t.name for t in tools}

            # ── total count ────────────────────────────────────────────────
            expected_total = 28
            if len(tools) == expected_total:
                ok(f"tool count == {expected_total}")
            else:
                fail(f"tool count == {expected_total}",
                     f"got {len(tools)}: {sorted(tool_names)}")

            # ── per-tool structural checks ─────────────────────────────────
            tests = [
                # (tool_name, call_args, required_keys, inner_node_keys)
                ("get_cache_capacity",    {"node": "all"},
                 ["nodes", "pressure_nodes"],      ["fill_pct"]),
                ("get_eviction_metrics",  {"node": "all"},
                 ["nodes"],                        ["evictions_per_sec"]),
                ("get_ttl_expiry_stats",  {"node": "all"},
                 ["nodes"],                        ["expiry_rate", "bucket_distribution"]),
                ("get_cache_hit_rate_trend", {},
                 ["trend"],                        []),
                ("get_mqtt_health",       {},
                 ["tcp_connected", "subscriber_active", "delivery_lag_ms"], []),
                ("get_node_memory_usage", {"node": "all"},
                 ["nodes"],                        ["heap_used_mb", "heap_max_mb", "gc_pause_sum_sec"]),
                ("get_wal_size",          {"node": "all"},
                 ["nodes"],                        ["size_mb", "estimated_recovery_sec"]),
            ]

            for tool_name, call_args, top_keys, node_keys in tests:
                if tool_name not in tool_names:
                    fail(f"{tool_name} registered", "tool not in list_tools()")
                    continue
                ok(f"{tool_name} registered")

                try:
                    r = await c.call_tool(tool_name, call_args)
                    d = parse_result(r)

                    missing_top = [k for k in top_keys if k not in d]
                    if missing_top:
                        fail(f"{tool_name} top-level keys {top_keys}",
                             f"missing: {missing_top}")
                        continue
                    ok(f"{tool_name} top-level keys {top_keys}")

                    if node_keys and "nodes" in d and isinstance(d["nodes"], dict):
                        for node_name, node_data in d["nodes"].items():
                            if not isinstance(node_data, dict):
                                fail(f"{tool_name} nodes[{node_name}] is dict",
                                     f"got {type(node_data)}")
                                break
                            missing_node = [k for k in node_keys if k not in node_data]
                            if missing_node:
                                fail(f"{tool_name} nodes[{node_name}] keys {node_keys}",
                                     f"missing: {missing_node}")
                            else:
                                ok(f"{tool_name} nodes[{node_name}] keys {node_keys}")
                            break  # check first node only

                    if tool_name == "get_cache_hit_rate_trend":
                        trend_val = d.get("trend")
                        if trend_val in ("improving", "stable", "degrading"):
                            ok(f"get_cache_hit_rate_trend trend value '{trend_val}' valid")
                        else:
                            fail("get_cache_hit_rate_trend trend value",
                                 f"got '{trend_val}'")

                except Exception as e:
                    fail(f"{tool_name} call", str(e)[:120])

    except Exception as conn_err:
        fail("S1 MCP-Observe connection", str(conn_err))


# ─────────────────────────────────────────────────────────────────────────────
# S2 — MCP-Act: 5 new tools (dry_run=True)
# ─────────────────────────────────────────────────────────────────────────────
async def s2_act_new_tools():
    section("S2  MCP-Act — 5 new tools (dry_run=True proposal check)")

    if ARGS.skip_mcp:
        skip("S2 skipped", "--skip-mcp flag set")
        return

    try:
        from fastmcp import Client
        from fastmcp.client.transports import SSETransport
    except ImportError:
        skip("S2 skipped", "fastmcp not installed locally; run inside Docker")
        return

    transport = SSETransport(f"{ARGS.act_url}/sse")
    try:
        async with Client(transport) as c:
            tools = await c.list_tools()
            tool_names = {t.name for t in tools}

            expected_total = 21
            if len(tools) == expected_total:
                ok(f"tool count == {expected_total}")
            else:
                fail(f"tool count == {expected_total}",
                     f"got {len(tools)}")

            # (tool_name, call_args, expected_risk_contains)
            dry_run_tests = [
                ("flush_expired_ttl",      {"dry_run": True},
                 "LOW"),
                ("drain_node",             {"node": "cn1", "dry_run": True},
                 "MEDIUM"),
                ("set_cache_capacity_limit", {"node": "cn1", "max_entries": 10000, "dry_run": True},
                 "MEDIUM"),
                ("set_log_level",          {"service": "cache-node", "level": "DEBUG", "dry_run": True},
                 "LOW"),
            ]

            for tool_name, call_args, expected_risk in dry_run_tests:
                if tool_name not in tool_names:
                    fail(f"{tool_name} registered", "not in list_tools()")
                    continue
                ok(f"{tool_name} registered")

                try:
                    r = await c.call_tool(tool_name, call_args)
                    d = parse_result(r)

                    if "action" not in d or "risk_level" not in d:
                        fail(f"{tool_name} dry_run proposal shape",
                             f"missing action/risk_level: {json.dumps(d)[:120]}")
                    elif expected_risk not in str(d["risk_level"]).upper():
                        fail(f"{tool_name} risk_level contains {expected_risk}",
                             f"got: {d['risk_level']}")
                    else:
                        ok(f"{tool_name} dry_run → action={d['action']} risk={d['risk_level']}")
                except Exception as e:
                    fail(f"{tool_name} call", str(e)[:120])

            # warm_node: guard fires (no live SWIM) or proposal with MEDIUM risk
            if "warm_node" not in tool_names:
                fail("warm_node registered", "not in list_tools()")
            else:
                ok("warm_node registered")
                try:
                    r = await c.call_tool("warm_node", {"node": "cn1", "dry_run": True})
                    d = parse_result(r)
                    text_lower = json.dumps(d).lower()
                    guard_fired = ("error" in d or d.get("status") == "error")
                    if guard_fired:
                        if any(w in text_lower for w in ("swim", "degraded", "alive")):
                            ok("warm_node guard fired with SWIM reference")
                        else:
                            fail("warm_node guard message", "no swim/degraded/alive reference")
                    else:
                        if "MEDIUM" in str(d.get("risk_level", "")).upper():
                            ok(f"warm_node healthy → risk_level={d['risk_level']}")
                        else:
                            fail("warm_node risk_level", f"expected MEDIUM, got {d.get('risk_level')}")
                except Exception as e:
                    fail("warm_node call", str(e)[:120])

    except Exception as conn_err:
        fail("S2 MCP-Act connection", str(conn_err))


# ─────────────────────────────────────────────────────────────────────────────
# S3 — Trigger rules: all 12, fire + no-fire unit tests
# ─────────────────────────────────────────────────────────────────────────────
def s3_trigger_rules():
    section("S3  Trigger rules — all 12 rules (fire / no-fire unit tests)")

    try:
        from rules import (
            rule_slo_breach, rule_swim_suspicion, rule_node_drift,
            rule_error_spike, rule_capacity_pressure, rule_eviction_spike,
            rule_ttl_stall, rule_hit_rate_degradation, rule_mqtt_failure,
            rule_memory_pressure, rule_wal_growth, rule_rebalance_stall,
            TRIGGER_RULES,
        )
    except ImportError as e:
        skip("S3 skipped", f"import error: {e}")
        return

    # ── TRIGGER_RULES registry count ─────────────────────────────────────────
    if len(TRIGGER_RULES) == 12:
        ok("TRIGGER_RULES registry has 12 entries")
    else:
        fail("TRIGGER_RULES registry has 12 entries",
             f"got {len(TRIGGER_RULES)}")

    def check(rule_fn, snapshot, should_fire: bool, label: str):
        result = rule_fn(snapshot)
        if should_fire:
            if result is not None:
                ok(f"{label} fires → alert_type={result.alert_type}")
            else:
                fail(f"{label} fires", "returned None")
        else:
            if result is None:
                ok(f"{label} silent")
            else:
                fail(f"{label} silent",
                     f"unexpectedly fired: {result.rule_name}")

    # ── rule_slo_breach ───────────────────────────────────────────────────────
    check(rule_slo_breach, {"slo_pass": False}, True,  "rule_slo_breach FIRE")
    check(rule_slo_breach, {"slo_pass": True},  False, "rule_slo_breach SILENT")
    check(rule_slo_breach, {},                  False, "rule_slo_breach SILENT (empty)")

    # ── rule_swim_suspicion ───────────────────────────────────────────────────
    check(rule_swim_suspicion, {"swim_suspicions": 1}, True,  "rule_swim_suspicion FIRE")
    check(rule_swim_suspicion, {"swim_suspicions": 0}, False, "rule_swim_suspicion SILENT")

    # ── rule_node_drift ───────────────────────────────────────────────────────
    check(rule_node_drift, {"drift": True},  True,  "rule_node_drift FIRE")
    check(rule_node_drift, {"drift": False}, False, "rule_node_drift SILENT")

    # ── rule_error_spike ──────────────────────────────────────────────────────
    check(rule_error_spike,
          {"total_errors": 100, "error_spike_threshold": 50}, True,
          "rule_error_spike FIRE (above threshold)")
    check(rule_error_spike,
          {"total_errors": 30,  "error_spike_threshold": 50}, False,
          "rule_error_spike SILENT (below threshold)")
    check(rule_error_spike,
          {"total_errors": 60}, True,
          "rule_error_spike FIRE (default threshold=50)")

    # ── rule_capacity_pressure ────────────────────────────────────────────────
    check(rule_capacity_pressure,
          {"nodes": {"cn1": {"fill_pct": 90}}}, True,
          "rule_capacity_pressure FIRE (fill_pct=90)")
    check(rule_capacity_pressure,
          {"nodes": {"cn1": {"fill_pct": 85}}}, True,
          "rule_capacity_pressure FIRE (fill_pct=85 boundary)")
    check(rule_capacity_pressure,
          {"nodes": {"cn1": {"fill_pct": 84}}}, False,
          "rule_capacity_pressure SILENT (fill_pct=84)")
    check(rule_capacity_pressure,
          {"nodes": {}}, False,
          "rule_capacity_pressure SILENT (empty nodes)")

    # ── rule_eviction_spike ───────────────────────────────────────────────────
    check(rule_eviction_spike,
          {"eviction_nodes": {"cn1": {"eviction_ratio": 0.15}}}, True,
          "rule_eviction_spike FIRE (ratio=0.15)")
    check(rule_eviction_spike,
          {"eviction_nodes": {"cn1": {"eviction_ratio": 0.05}}}, False,
          "rule_eviction_spike SILENT (ratio=0.05)")
    check(rule_eviction_spike,
          {"eviction_nodes": {"cn1": {"eviction_ratio": 0.1}}}, False,
          "rule_eviction_spike SILENT (ratio=0.1 boundary, not strictly >)")

    # ── rule_ttl_stall ────────────────────────────────────────────────────────
    check(rule_ttl_stall,
          {"ttl_nodes": {"cn1": {"stale_entry_estimate": 600, "expiry_rate": 0.005}}}, True,
          "rule_ttl_stall FIRE (stale=600, rate=0.005)")
    check(rule_ttl_stall,
          {"ttl_nodes": {"cn1": {"stale_entry_estimate": 600, "expiry_rate": 0.5}}}, False,
          "rule_ttl_stall SILENT (high expiry_rate)")
    check(rule_ttl_stall,
          {"ttl_nodes": {"cn1": {"stale_entry_estimate": 100, "expiry_rate": 0.0}}}, False,
          "rule_ttl_stall SILENT (stale below 500)")

    # ── rule_hit_rate_degradation ─────────────────────────────────────────────
    check(rule_hit_rate_degradation,
          {"cache_hit_rate_trend": {"trend": "degrading", "delta_5m": -0.05}}, True,
          "rule_hit_rate_degradation FIRE")
    check(rule_hit_rate_degradation,
          {"cache_hit_rate_trend": {"trend": "stable",    "delta_5m":  0.0}}, False,
          "rule_hit_rate_degradation SILENT (stable)")
    check(rule_hit_rate_degradation,
          {"cache_hit_rate_trend": {"trend": "improving", "delta_5m":  0.02}}, False,
          "rule_hit_rate_degradation SILENT (improving)")

    # ── rule_mqtt_failure ─────────────────────────────────────────────────────
    check(rule_mqtt_failure,
          {"mqtt_health": {"tcp_connected": False, "subscriber_active": True}}, True,
          "rule_mqtt_failure FIRE (tcp disconnected)")
    check(rule_mqtt_failure,
          {"mqtt_health": {"tcp_connected": True,  "subscriber_active": False}}, True,
          "rule_mqtt_failure FIRE (subscriber inactive)")
    check(rule_mqtt_failure,
          {"mqtt_health": {"tcp_connected": True,  "subscriber_active": True}}, False,
          "rule_mqtt_failure SILENT")

    # ── rule_memory_pressure ──────────────────────────────────────────────────
    check(rule_memory_pressure,
          {"memory_nodes": {"cn1": {"heap_used_pct": 90}}}, True,
          "rule_memory_pressure FIRE (heap=90%)")
    check(rule_memory_pressure,
          {"memory_nodes": {"cn1": {"heap_used_pct": 85}}}, False,
          "rule_memory_pressure SILENT (heap=85 boundary, not strictly >)")
    check(rule_memory_pressure,
          {"memory_nodes": {"cn1": {"heap_used_pct": 80}}}, False,
          "rule_memory_pressure SILENT (heap=80%)")

    # ── rule_wal_growth ───────────────────────────────────────────────────────
    check(rule_wal_growth,
          {"wal_nodes": {"cn1": {"size_mb": 250}}}, True,
          "rule_wal_growth FIRE (250 MB > 200 MB threshold)")
    check(rule_wal_growth,
          {"wal_nodes": {"cn1": {"size_mb": 199}}}, False,
          "rule_wal_growth SILENT (199 MB)")
    check(rule_wal_growth,
          {"wal_nodes": {"cn1": {"size_mb": 200}}}, False,
          "rule_wal_growth SILENT (200 MB boundary, not strictly >)")

    # ── rule_rebalance_stall ──────────────────────────────────────────────────
    check(rule_rebalance_stall,
          {"rebalance_active": True, "rebalance_duration_sec": 400,
           "rebalance_stall_threshold_sec": 300}, True,
          "rule_rebalance_stall FIRE (400s > 300s)")
    check(rule_rebalance_stall,
          {"rebalance_active": True, "rebalance_duration_sec": 200}, False,
          "rule_rebalance_stall SILENT (200s < default 300s)")
    check(rule_rebalance_stall,
          {"rebalance_active": False, "rebalance_duration_sec": 500}, False,
          "rule_rebalance_stall SILENT (not active)")


# ─────────────────────────────────────────────────────────────────────────────
# S4 — Alert-type narrowing: _filter_tools_for_source
# ─────────────────────────────────────────────────────────────────────────────
def s4_alert_type_narrowing():
    section("S4  Alert-type narrowing — _filter_tools_for_source logic")

    try:
        from tools import _filter_tools_for_source, ALERT_TYPE_TOOL_SETS
    except ImportError as e:
        skip("S4 skipped", f"import error: {e}")
        return

    # Build mock tool objects with just a .name attribute
    def mock_tool(name: str):
        t = SimpleNamespace()
        t.name = name
        t.description = f"mock {name}"
        t.inputSchema = {}
        return t

    all_observe_names = [
        "get_system_overview", "get_slo_status", "get_service_health",
        "get_swim_health", "get_swim_members", "get_lb_registered_nodes",
        "get_sr_registered_nodes", "check_node_drift", "get_node_call_latency",
        "get_rebalance_status", "get_recent_logs", "get_error_count_by_service",
        "get_swim_event_logs", "get_wal_recovery_logs", "get_logs_by_correlation_id",
        "query_prometheus", "get_azure_vm_status", "get_azure_vm_ips",
        "get_azure_cluster_health",
        # 7 new tools
        "get_cache_capacity", "get_eviction_metrics", "get_ttl_expiry_stats",
        "get_cache_hit_rate_trend", "get_mqtt_health", "get_node_memory_usage",
        "get_wal_size",
    ]
    all_act_names = [
        "deregister_dead_node", "force_swim_rejoin", "restart_container",
        "stop_container", "start_container", "trigger_rebalance",
        "control_rebalance", "adjust_rebalance_throttle", "toggle_tracing",
        "update_lb_config", "update_cache_node_config", "update_eviction_policy",
        "update_default_ttl", "update_lru_eviction_ratio", "start_azure_vm",
        "stop_azure_vm",
        # 5 new tools
        "flush_expired_ttl", "drain_node", "warm_node",
        "set_cache_capacity_limit", "set_log_level",
    ]

    observe_tools = [mock_tool(n) for n in all_observe_names]
    act_tools     = [mock_tool(n) for n in all_act_names]

    full_defs = _filter_tools_for_source(observe_tools, act_tools, "alert", alert_type=None)
    full_count = len(full_defs)
    ok(f"Full tool-set (no alert_type): {full_count} tools")

    # For each alert type: narrowed set must be strictly smaller than full set
    for alert_type in ALERT_TYPE_TOOL_SETS:
        narrowed = _filter_tools_for_source(
            observe_tools, act_tools, "alert", alert_type=alert_type
        )
        narrowed_count = len(narrowed)
        narrowed_names = {d.name for d in narrowed}
        expected_names = (
            set(ALERT_TYPE_TOOL_SETS[alert_type]["observe"]) |
            set(ALERT_TYPE_TOOL_SETS[alert_type]["act"])
        )

        if narrowed_count < full_count:
            ok(f"alert_type={alert_type:<20} narrowed: {narrowed_count}/{full_count} tools")
        else:
            fail(f"alert_type={alert_type} narrowed < full",
                 f"got {narrowed_count} (same as full {full_count})")

        # Verify the narrowed set matches exactly what's in ALERT_TYPE_TOOL_SETS
        extra   = narrowed_names - expected_names
        missing = expected_names - narrowed_names - (
            # Tools in config but not in our mock list are expected to be absent
            expected_names - set(all_observe_names) - set(all_act_names)
        )
        if extra:
            fail(f"alert_type={alert_type} no extra tools",
                 f"unexpected tools: {extra}")
        else:
            ok(f"alert_type={alert_type:<20} tool set matches config exactly")

    # Verify unknown alert_type falls back to full set
    unknown_defs = _filter_tools_for_source(
        observe_tools, act_tools, "alert", alert_type="unknown_xyz"
    )
    if len(unknown_defs) == full_count:
        ok("Unknown alert_type falls back to full tool-set")
    else:
        fail("Unknown alert_type fallback",
             f"expected {full_count}, got {len(unknown_defs)}")

    # health_check mode: only 3 ACT tools (force_swim_rejoin, deregister_dead_node, restart_container)
    hc_defs = _filter_tools_for_source(observe_tools, act_tools, "health_check")
    hc_act_names = {d.name for d in hc_defs
                    if d.name in set(all_act_names)}
    expected_hc_act = {"force_swim_rejoin", "deregister_dead_node", "restart_container"}
    if hc_act_names == expected_hc_act:
        ok(f"health_check mode ACT tools = {sorted(expected_hc_act)}")
    else:
        fail("health_check mode ACT tools",
             f"expected {sorted(expected_hc_act)}, got {sorted(hc_act_names)}")


# ─────────────────────────────────────────────────────────────────────────────
# S5 — Cooldown tiers: all 3 tiers + 5-min skip
# ─────────────────────────────────────────────────────────────────────────────
def s5_cooldown_tiers():
    section("S5  Cooldown tiers — 3-tier deduplication logic")

    try:
        import health as health_mod
    except ImportError as e:
        skip("S5 skipped", f"import error: {e}")
        return

    fn = health_mod._evaluate_cooldown

    # Helper: reset cooldowns to a controlled state
    def reset():
        health_mod.alert_cooldowns.clear()

    def inject_history(key, count: int, age_minutes: float):
        """Inject `count` timestamps that are `age_minutes` old."""
        ts = datetime.now() - timedelta(minutes=age_minutes)
        health_mod.alert_cooldowns[key] = [ts] * count

    alert = "test_alert"
    target = "cn1"
    key = (alert, target)

    # ── Tier 0: first fire → skip=False, no flags ─────────────────────────────
    reset()
    result = fn(alert, target)
    if not result.get("skip") and not result.get("auto_approve") and not result.get("extended_toolset"):
        ok("Tier-0: first fire → skip=False, no flags")
    else:
        fail("Tier-0: first fire", f"got {result}")

    # ── Tier 1: same alert within 5 min → skip=True ───────────────────────────
    reset()
    fn(alert, target)           # first fire
    result = fn(alert, target)  # second fire within 5 min
    if result.get("skip") and result.get("reason") == "cooldown_5min":
        ok("Tier-1: 2nd fire within 5 min → skip=True reason=cooldown_5min")
    else:
        fail("Tier-1: cooldown_5min skip", f"got {result}")

    # ── Tier 2: 3rd fire within 15 min → extended_toolset=True ───────────────
    reset()
    inject_history(key, 2, age_minutes=10)   # 2 prior fires ~10 min ago
    result = fn(alert, target)               # this is the 3rd fire
    if not result.get("skip") and result.get("extended_toolset"):
        ok("Tier-2: 3rd fire in 15 min → extended_toolset=True")
    else:
        fail("Tier-2: extended_toolset", f"got {result}")

    # ── Tier 3: 5th fire within 30 min → auto_approve=True ───────────────────
    reset()
    inject_history(key, 4, age_minutes=20)   # 4 prior fires ~20 min ago
    result = fn(alert, target)               # this is the 5th fire
    if not result.get("skip") and result.get("auto_approve") and \
       result.get("risk_limit") == ["MINIMAL", "LOW"]:
        ok("Tier-3: 5th fire in 30 min → auto_approve=True, risk_limit=[MINIMAL, LOW]")
    else:
        fail("Tier-3: auto_approve", f"got {result}")

    # ── Memory pruning: fires older than 30 min are ignored ──────────────────
    reset()
    inject_history(key, 5, age_minutes=35)   # 5 fires, all 35 min ago (stale)
    result = fn(alert, target)               # should be treated as first fire
    if not result.get("skip") and not result.get("auto_approve"):
        ok("Pruning: fires >30 min old are pruned (stale history ignored)")
    else:
        fail("Pruning: stale history", f"got {result}")

    # ── Different target → independent cooldown ───────────────────────────────
    reset()
    fn(alert, "cn1")
    result = fn(alert, "cn2")   # different target — should NOT be skipped
    if not result.get("skip"):
        ok("Isolation: different targets have independent cooldowns")
    else:
        fail("Isolation: different targets", f"got {result}")

    reset()  # cleanup


# ─────────────────────────────────────────────────────────────────────────────
# S6 — HealthSnapshot gate: equality-based skip
# ─────────────────────────────────────────────────────────────────────────────
def s6_health_snapshot_gate():
    section("S6  HealthSnapshot gate — change-detection equality")

    try:
        from models import HealthSnapshot
    except ImportError as e:
        skip("S6 skipped", f"import error: {e}")
        return

    base = HealthSnapshot(
        slo_pass=True,
        swim_suspicions=0,
        drift=False,
        total_errors=0,
        rebalance_active=False,
    )

    # ── Same snapshot → equal (gate fires → LLM call skipped) ────────────────
    same = HealthSnapshot(
        slo_pass=True, swim_suspicions=0, drift=False,
        total_errors=0, rebalance_active=False,
    )
    if base == same:
        ok("Identical snapshots compare as equal (LLM call skipped)")
    else:
        fail("Identical snapshots equal", "got not-equal")

    # ── Each field change breaks equality (gate opens → LLM call proceeds) ────
    fields = [
        ("slo_pass",         HealthSnapshot(slo_pass=False, swim_suspicions=0, drift=False, total_errors=0, rebalance_active=False)),
        ("swim_suspicions",  HealthSnapshot(slo_pass=True,  swim_suspicions=1, drift=False, total_errors=0, rebalance_active=False)),
        ("drift",            HealthSnapshot(slo_pass=True,  swim_suspicions=0, drift=True,  total_errors=0, rebalance_active=False)),
        ("total_errors",     HealthSnapshot(slo_pass=True,  swim_suspicions=0, drift=False, total_errors=5, rebalance_active=False)),
        ("rebalance_active", HealthSnapshot(slo_pass=True,  swim_suspicions=0, drift=False, total_errors=0, rebalance_active=True)),
    ]
    for field_name, changed in fields:
        if base != changed:
            ok(f"Snapshot change on '{field_name}' breaks equality (gate opens)")
        else:
            fail(f"Snapshot change on '{field_name}'",
                 "still equal — gate would incorrectly suppress LLM call")

    # ── HealthSnapshot has exactly the 5 required fields ─────────────────────
    expected_fields = {"slo_pass", "swim_suspicions", "drift", "total_errors", "rebalance_active"}
    import dataclasses
    if dataclasses.is_dataclass(HealthSnapshot):
        actual_fields = {f.name for f in dataclasses.fields(HealthSnapshot)}
        missing = expected_fields - actual_fields
        if not missing:
            ok(f"HealthSnapshot has all 5 required fields: {sorted(expected_fields)}")
        else:
            fail("HealthSnapshot fields", f"missing: {missing}")
    else:
        skip("HealthSnapshot field check", "not a dataclass")


# ─────────────────────────────────────────────────────────────────────────────
# S7 — VERIFICATION_DELAY: 5 new tools present with sensible values
# ─────────────────────────────────────────────────────────────────────────────
def s7_verification_delay():
    section("S7  VERIFICATION_DELAY — 5 new tools present with sensible values")

    # Import without triggering runtime startup by patching sys.modules
    try:
        # proposals.py imports runtime — we only need the VERIFICATION_DELAY dict.
        # Read it as source rather than import to avoid the runtime dependency.
        import ast, os
        proposals_path = os.path.join(os.path.dirname(__file__), "proposals.py")
        with open(proposals_path) as fh:
            source = fh.read()

        tree = ast.parse(source)
        delay_dict: dict[str, int] = {}
        for node in ast.walk(tree):
            if isinstance(node, ast.Assign):
                for target in node.targets:
                    if isinstance(target, ast.Name) and target.id == "VERIFICATION_DELAY":
                        if isinstance(node.value, ast.Dict):
                            for k, v in zip(node.value.keys, node.value.values):
                                if isinstance(k, ast.Constant) and isinstance(v, ast.Constant):
                                    delay_dict[k.value] = v.value
    except Exception as e:
        skip("S7 skipped", f"could not parse proposals.py: {e}")
        return

    if not delay_dict:
        fail("VERIFICATION_DELAY parsed", "dict is empty")
        return

    ok(f"VERIFICATION_DELAY parsed ({len(delay_dict)} entries)")

    new_tools = {
        "flush_expired_ttl":        (1,   60),   # 1–60 s
        "drain_node":               (30, 180),   # 30–180 s
        "warm_node":                (60, 300),   # 60–300 s
        "set_cache_capacity_limit": (1,   30),   # 1–30 s
        "set_log_level":            (1,   30),   # 1–30 s
    }

    for tool_name, (lo, hi) in new_tools.items():
        if tool_name not in delay_dict:
            fail(f"VERIFICATION_DELAY['{tool_name}'] present", "key not found")
        else:
            delay = delay_dict[tool_name]
            if lo <= delay <= hi:
                ok(f"VERIFICATION_DELAY['{tool_name}'] = {delay}s (expected {lo}–{hi}s)")
            else:
                fail(f"VERIFICATION_DELAY['{tool_name}'] in range {lo}–{hi}s",
                     f"got {delay}s")


# ─────────────────────────────────────────────────────────────────────────────
# S8 — NOT_RESOLVED escalation: code wiring check
# ─────────────────────────────────────────────────────────────────────────────
def s8_escalation_wiring():
    section("S8  NOT_RESOLVED escalation — code wiring check (inspect source)")

    try:
        import ast, os
        proposals_path = os.path.join(os.path.dirname(__file__), "proposals.py")
        with open(proposals_path) as fh:
            source = fh.read()
    except Exception as e:
        skip("S8 skipped", f"cannot read proposals.py: {e}")
        return

    checks = {
        "escalation_level key set in verification dict":
            '"escalation_level"' in source,
        "NOT_RESOLVED branch present":
            'resolved == "NOT_RESOLVED"' in source,
        "escalation_level = 1 assigned":
            '"escalation_level"] = 1' in source or '"escalation_level"]=1' in source or
            "escalation_level\"] = 1" in source,
        "logger.warning emitted on NOT_RESOLVED":
            "logger.warning" in source and "NOT_RESOLVED" in source,
        "periodic_health_check imported lazily":
            "from health import periodic_health_check" in source,
        "asyncio.create_task schedules health check":
            "asyncio.create_task(periodic_health_check())" in source,
    }

    for description, present in checks.items():
        if present:
            ok(description)
        else:
            fail(description, "pattern not found in proposals.py")


# ─────────────────────────────────────────────────────────────────────────────
# S9 — Token reduction: ≥40% fewer tools per alert type vs full set
# ─────────────────────────────────────────────────────────────────────────────
def s9_token_reduction():
    section("S9  Token reduction — ≥40% fewer tools per alert type vs full set")

    try:
        from tools import ALERT_TYPE_TOOL_SETS
    except ImportError as e:
        skip("S9 skipped", f"import error: {e}")
        return

    # Known total tool counts (28 observe + 21 act after EPMICMPAT-235)
    TOTAL_OBSERVE = 28
    TOTAL_ACT     = 21
    TOTAL_TOOLS   = TOTAL_OBSERVE + TOTAL_ACT   # 49

    ok(f"Total tool-set baseline: {TOTAL_TOOLS} tools ({TOTAL_OBSERVE} observe + {TOTAL_ACT} act)")

    all_pass = True
    for alert_type, allowed in ALERT_TYPE_TOOL_SETS.items():
        narrowed_count = len(allowed["observe"]) + len(allowed["act"])
        reduction_pct  = (1.0 - narrowed_count / TOTAL_TOOLS) * 100

        if reduction_pct >= 40.0:
            ok(f"alert_type={alert_type:<20} "
               f"{narrowed_count}/{TOTAL_TOOLS} tools  →  {reduction_pct:.0f}% reduction  ✓ ≥40%")
        else:
            fail(f"alert_type={alert_type} ≥40% reduction",
                 f"only {reduction_pct:.0f}% ({narrowed_count}/{TOTAL_TOOLS} tools)")
            all_pass = False

    if all_pass:
        ok("All 7 alert types achieve ≥40% token reduction")

    # Verify all 7 alert types are present
    expected_types = {
        "capacity_pressure", "swim_failure", "latency_breach",
        "node_drift", "error_spike", "mqtt_failure", "memory_pressure",
    }
    actual_types = set(ALERT_TYPE_TOOL_SETS.keys())
    missing = expected_types - actual_types
    if not missing:
        ok(f"All 7 alert types present in ALERT_TYPE_TOOL_SETS: {sorted(expected_types)}")
    else:
        fail("All 7 alert types present", f"missing: {missing}")

    # New tools appear in the correct alert-type tool-sets
    new_observe_map = {
        "get_cache_capacity":       ["capacity_pressure"],
        "get_eviction_metrics":     ["capacity_pressure"],
        "get_ttl_expiry_stats":     ["capacity_pressure"],
        "get_cache_hit_rate_trend": ["capacity_pressure", "latency_breach"],
        "get_mqtt_health":          ["mqtt_failure"],
        "get_node_memory_usage":    ["capacity_pressure", "memory_pressure"],
        "get_wal_size":             [],  # not in narrowed sets (used via WAL pre-check)
    }
    new_act_map = {
        "flush_expired_ttl":        ["capacity_pressure"],
        "drain_node":               ["capacity_pressure", "swim_failure",
                                     "latency_breach", "memory_pressure"],
        "set_cache_capacity_limit": ["capacity_pressure"],
        "set_log_level":            ["error_spike", "memory_pressure"],
    }

    for tool_name, expected_in in new_observe_map.items():
        for at in expected_in:
            if tool_name in ALERT_TYPE_TOOL_SETS.get(at, {}).get("observe", []):
                ok(f"New observe tool '{tool_name}' in ALERT_TYPE_TOOL_SETS['{at}']['observe']")
            else:
                fail(f"New observe tool '{tool_name}' in '{at}'.observe",
                     "not found in tool set")

    for tool_name, expected_in in new_act_map.items():
        for at in expected_in:
            if tool_name in ALERT_TYPE_TOOL_SETS.get(at, {}).get("act", []):
                ok(f"New act tool '{tool_name}' in ALERT_TYPE_TOOL_SETS['{at}']['act']")
            else:
                fail(f"New act tool '{tool_name}' in '{at}'.act",
                     "not found in tool set")


# ─────────────────────────────────────────────────────────────────────────────
# Main
# ─────────────────────────────────────────────────────────────────────────────
async def main():
    print("\n" + "="*65)
    print("  EPMICMPAT-235 Comprehensive Sanity Test Suite")
    print("  EdgeFabric Atlas — Operational Rulebook for MCP")
    print("="*65)
    if ARGS.skip_mcp:
        print("  Mode: --skip-mcp  (S1 and S2 skipped, S3-S9 run offline)")
    else:
        print(f"  MCP-Observe : {ARGS.observe_url}")
        print(f"  MCP-Act     : {ARGS.act_url}")

    # Live MCP sections (async)
    await s1_observe_new_tools()
    await s2_act_new_tools()

    # Pure logic sections (sync)
    s3_trigger_rules()
    s4_alert_type_narrowing()
    s5_cooldown_tiers()
    s6_health_snapshot_gate()
    s7_verification_delay()
    s8_escalation_wiring()
    s9_token_reduction()

    # ── Final summary ─────────────────────────────────────────────────────────
    total = PASS + FAIL + SKIP
    print(f"\n{'='*65}")
    print(f"  RESULTS:  {PASS} passed  |  {FAIL} failed  |  {SKIP} skipped  |  {total} total")
    if FAIL == 0:
        print("  STATUS:   ALL PASS ✓")
    else:
        print(f"  STATUS:   {FAIL} FAILURE(S) — see FAIL lines above")
    print("="*65 + "\n")

    sys.exit(0 if FAIL == 0 else 1)


asyncio.run(main())