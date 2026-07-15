"""Periodic health monitor, alert cooldown logic, and escalation helpers."""

import json
import logging
import uuid
from datetime import datetime, timedelta, timezone
from typing import Optional

from fastmcp import Client
from fastmcp.client.transports import SSETransport

import runtime
from loop import _run_agent_loop
from models import HealthSnapshot, TriggerEvent
from rules import TRIGGER_RULES
from state import health_reports, pending_proposals

logger = logging.getLogger(__name__)

# ── Alert deduplication state ─────────────────────────────────────────────────
alert_cooldowns: dict = {}

# ── Health-check change-detection state ──────────────────────────────────────
_last_health_snapshot: Optional[HealthSnapshot] = None
_health_check_cycle_count: int = 0


def _evaluate_cooldown(alert_name: str, target: str) -> dict:
    """3-tier cooldown logic for alert deduplication and escalation.

    Tier 1 — 5-min skip: same (alert_name, target) pair fired within 5 minutes
             → return {skip: True, reason: 'cooldown_5min'}
    Tier 2 — 3rd fire in 15 min: extended tool-set flag
             → return {skip: False, extended_toolset: True}
    Tier 3 — 5th fire in 30 min: auto-approve MINIMAL/LOW risk only
             → return {skip: False, auto_approve: True, risk_limit: ['MINIMAL', 'LOW']}

    Prunes entries older than 30 minutes on every evaluation to bound memory growth.
    """
    now = datetime.now()
    key = (alert_name, target)

    history = alert_cooldowns.get(key, [])

    cutoff_30m = now - timedelta(minutes=30)
    history = [ts for ts in history if ts > cutoff_30m]

    cutoff_5m = now - timedelta(minutes=5)
    recent_5m = [ts for ts in history if ts > cutoff_5m]
    if recent_5m:
        alert_cooldowns[key] = history
        return {"skip": True, "reason": "cooldown_5min"}

    cutoff_15m = now - timedelta(minutes=15)
    recent_15m = [ts for ts in history if ts > cutoff_15m]

    result = {"skip": False}
    if len(history) >= 4:  # 5th fire (0-indexed)
        result["auto_approve"] = True
        result["risk_limit"] = ["MINIMAL", "LOW"]
    elif len(recent_15m) >= 2:  # 3rd fire in 15 min
        result["extended_toolset"] = True

    history.append(now)
    alert_cooldowns[key] = history

    return result


def _apply_escalation(alert_type: Optional[str], escalation_level: int) -> dict:
    """Returns tool-set config based on escalation level."""
    if escalation_level == 0:
        return {"mode": "observe_only", "alert_type": alert_type}
    elif escalation_level == 1:
        return {"mode": "observe_and_act", "alert_type": alert_type}
    elif escalation_level == 2:
        return {"mode": "observe_and_act", "alert_type": alert_type, "auto_approve_risk": ["MINIMAL", "LOW"]}
    else:
        return {"mode": "observe_and_act_extended", "alert_type": None, "notify_operator": True}


async def periodic_health_check():
    """Triggered every N minutes by scheduler.

    HealthSnapshot gate: skips the LLM call when the system state has not
    changed since the last cycle. Force-checks every 3rd cycle regardless,
    to catch sustained issues that never clear between snapshots.

    Evaluates all 12 TRIGGER_RULES against the live overview dict. If any
    rule fires, _run_agent_loop is called with the highest-severity event's
    alert_type. If no rule fires, _run_agent_loop is still called for the
    routine health digest unless the snapshot is unchanged.
    """
    global _last_health_snapshot, _health_check_cycle_count

    _health_check_cycle_count += 1
    # Don't force a re-check when approvals are already waiting — the human
    # decision takes priority; a new LLM cycle would only add more proposals.
    has_pending = any(p.get("status") == "pending" for p in pending_proposals.values())
    force_check = (_health_check_cycle_count % 3 == 0) and not has_pending

    try:
        overview: dict = {}
        try:
            async with Client(SSETransport(runtime.ARGS.mcp_observe_url)) as mcp_observe:
                raw = await mcp_observe.call_tool("get_system_overview", {})
            if isinstance(raw, list):
                text = next((c.text if hasattr(c, "text") else str(c) for c in raw), str(raw))
                try:
                    overview = json.loads(text)
                except Exception:
                    overview = {}
            elif isinstance(raw, dict):
                overview = raw
        except Exception as fetch_err:
            logger.warning(f"[health_check] Could not fetch get_system_overview: {fetch_err}")

        summary = overview.get("summary", {})
        error_services = overview.get("error_counts", {}).get("services", [])
        total_errors = sum(
            s.get("error_count", 0) for s in error_services if isinstance(s, dict)
        )
        rebal = overview.get("rebalance", {})
        rebal_status = rebal.get("status", "IDLE") if isinstance(rebal, dict) else "IDLE"

        current_snapshot = HealthSnapshot(
            slo_pass=(summary.get("overall_slo_status", "HEALTHY") == "HEALTHY"),
            swim_suspicions=summary.get("swim_suspicion_count", 0),
            drift=summary.get("ring_registry_drift", False),
            total_errors=total_errors,
            rebalance_active=(rebal_status not in ("IDLE", "error")),
        )

        if current_snapshot == _last_health_snapshot and not force_check:
            logger.info("[health_check] No change detected — skipping LLM call")
            return

        _last_health_snapshot = current_snapshot

        fired_events: list[TriggerEvent] = []
        for rule in TRIGGER_RULES:
            event = rule["fn"](overview)
            if event is not None:
                fired_events.append(event)
                logger.info(
                    f"[health_check] Rule fired: {rule['name']} (alert_type={event.alert_type})"
                )

        triggered_alert_type: Optional[str] = None
        if fired_events:
            severity_order = {"critical": 1, "warning": 2}
            top_event = min(fired_events, key=lambda e: severity_order.get(e.severity, 99))
            triggered_alert_type = top_event.alert_type

        if triggered_alert_type:
            user_msg = (
                f"Run the routine health check now. "
                f"[Triggered by rule(s): {', '.join(e.rule_name for e in fired_events)}]"
            )
        else:
            user_msg = "Run the routine health check now."

        result = await _run_agent_loop(
            user_msg,
            use_act_tools=True,
            source="health_check",
        )
        report = {
            "id": str(uuid.uuid4())[:8],
            "timestamp": datetime.now(timezone.utc).isoformat(),
            "summary": result["answer"],
            "tool_calls": result["tool_calls"],
            "proposals": [p["id"] for p in result["proposals"]],
            "triggered_by": [e.rule_name for e in fired_events],
            "alert_type": triggered_alert_type,
        }
        health_reports.insert(0, report)
        if len(health_reports) > 50:
            health_reports.pop()

    except Exception as e:
        health_reports.insert(0, {
            "id": str(uuid.uuid4())[:8],
            "timestamp": datetime.now(timezone.utc).isoformat(),
            "summary": f"❌ Health check failed: {e}",
            "tool_calls": [],
            "proposals": [],
        })


