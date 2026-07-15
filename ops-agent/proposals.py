"""Proposal execution, WAL pre-check, and post-action verification.

Proposals are created by the LLM loop (dry_run=True ACT tool calls) and stored
in state.pending_proposals. When a human approves via POST /agent/approve/:id,
_execute_action re-runs the tool with dry_run=False, then schedules _verify_action
as a background task to confirm the outcome after the cluster settles.
"""

import asyncio
import json
import logging
from datetime import datetime, timezone
from typing import Optional

from fastapi.responses import JSONResponse
from fastmcp import Client
from fastmcp.client.transports import SSETransport

import runtime
from loop import _run_agent_loop
from state import pending_proposals, action_history

logger = logging.getLogger(__name__)

PROPOSAL_EXPIRY_SEC = 30 * 60  # 30 min

# How long to wait (seconds) before the background verification check runs.
VERIFICATION_DELAY: dict[str, int] = {
    "restart_container":         15,
    "start_container":           15,
    "stop_container":            45,   # SWIM detects DEAD in ~30s + SR/LB propagation
    "deregister_dead_node":      25,   # SR deregistration + MQTT propagation
    "force_swim_rejoin":         35,   # 2–3 SWIM probe cycles (15s each)
    "trigger_rebalance":        120,   # rebalance takes 60–90s to show progress
    "control_rebalance":         20,
    "adjust_rebalance_throttle": 25,
    "toggle_tracing":            10,
    "update_lb_config":          15,
    "update_cache_node_config":  15,
    "update_eviction_policy":    15,
    "update_default_ttl":        15,
    "start_azure_vm":           180,   # VM boot + Spring Boot startup
    "stop_azure_vm":             60,
    # New tools added for EPMICMPAT-235
    "flush_expired_ttl":         30,   # Prometheus expiry metrics update within ~30s
    "drain_node":                90,   # Drain completes within ~60–90s
    "warm_node":                120,   # Bulk seed operation; check after 2 min
    "set_cache_capacity_limit":  15,   # Spring Actuator config update is instant
    "set_log_level":             10,   # Log level change is instant
}
_DEFAULT_VERIFY_DELAY = 60


async def _check_wal_before_restart(proposal: dict, force: bool = False) -> Optional[JSONResponse]:
    """Check WAL size before allowing restart_container approval.

    Returns a 409 JSONResponse if WAL on any targeted node exceeds 500 MB
    (and force=False). Returns None if the check passes or is not applicable.
    Non-blocking on MCP Observe errors — a connectivity failure is logged as
    a warning and the approval is allowed through.
    """
    if proposal.get("action") != "restart_container" and proposal.get("tool") != "restart_container":
        return None

    target_node = proposal.get("target", proposal.get("args", {}).get("container", "all"))
    if isinstance(target_node, str) and target_node.startswith("cache-"):
        target_node = target_node[len("cache-"):]

    try:
        async with Client(SSETransport(runtime.ARGS.mcp_observe_url)) as mcp_observe:
            raw = await mcp_observe.call_tool("get_wal_size", {"node": target_node or "all"})

        if isinstance(raw, list):
            text = next((c.text if hasattr(c, "text") else str(c) for c in raw), str(raw))
            try:
                wal_result = json.loads(text)
            except Exception:
                wal_result = {}
        elif isinstance(raw, dict):
            wal_result = raw
        else:
            wal_result = {}

        if isinstance(wal_result, dict) and wal_result.get("status") == "ok":
            nodes = wal_result.get("nodes", {})
            for node_name, node_data in nodes.items():
                if isinstance(node_data, dict):
                    size_mb = node_data.get("size_mb", 0)
                    recovery_sec = node_data.get("estimated_recovery_sec", 0)
                    if size_mb > 500 and not force:
                        return JSONResponse(
                            status_code=409,
                            content={
                                "blocked": True,
                                "reason": "WAL too large",
                                "wal_size_mb": size_mb,
                                "estimated_recovery_sec": recovery_sec,
                                "message": (
                                    f"Approve blocked — WAL size {size_mb:.1f} MB exceeds 500 MB threshold. "
                                    f"Estimated recovery: {recovery_sec:.0f}s. Use force=true to override."
                                ),
                            },
                        )
                    elif size_mb > 500 and force:
                        logger.warning(
                            f"WAL pre-check overridden by operator (force=true) "
                            f"for node={node_name}, wal_size_mb={size_mb:.1f}"
                        )
    except Exception as e:
        logger.warning(f"WAL pre-check failed (non-blocking): {e}")

    return None


async def _execute_action(proposal: dict) -> dict:
    """Execute an approved action (call MCP Act with dry_run=False).

    Raises RuntimeError if the tool returns a status of "error" so the
    approve_proposal handler can mark the proposal as "failed" instead of
    silently treating it as approved (e.g. when Docker CLI is unavailable).
    """
    try:
        async with Client(SSETransport(runtime.ARGS.mcp_act_url)) as mcp_act:
            args = dict(proposal["args"])
            args["dry_run"] = False
            result = await mcp_act.call_tool(proposal["tool"], args)

            # FastMCP returns a list of Content objects; extract the text payload.
            result_data = result
            if isinstance(result, list) and result:
                first = result[0]
                text = getattr(first, "text", None) or str(first)
                try:
                    result_data = json.loads(text)
                except Exception:
                    result_data = {"raw": text}

            if isinstance(result_data, dict) and result_data.get("status") == "error":
                docker_err = result_data.get("docker_response", {})
                err_detail = docker_err.get("error") if isinstance(docker_err, dict) else None
                raise RuntimeError(err_detail or result_data.get("error", "tool returned status=error"))

            return {
                "tool": proposal["tool"],
                "args": args,
                "result": result_data,
                "executed_at": datetime.now(timezone.utc).isoformat(),
            }
    except RuntimeError:
        raise
    except Exception as e:
        return {
            "tool": proposal["tool"],
            "args": proposal["args"],
            "result": f"Acknowledged (MCP Act unavailable): {e}",
            "executed_at": datetime.now(timezone.utc).isoformat(),
        }


def _build_verification_prompt(proposal: dict) -> str:
    """Build a focused, tool-specific verification prompt."""
    tool = proposal["tool"]
    args = proposal.get("args", {})
    delay = VERIFICATION_DELAY.get(tool, _DEFAULT_VERIFY_DELAY)

    if tool in ("restart_container", "start_container"):
        container = args.get("container", "unknown")
        return (
            f"I just executed '{tool}' on container '{container}' ({delay}s ago). "
            f"Verify: (1) is the actuator health UP? (2) did it rejoin SWIM (check SWIM members)? "
            f"(3) is it registered in SR and on the LB ring? (4) are SLOs recovering? "
            f"Note: Spring Boot startup takes 30-45s and SWIM rejoin takes up to 45s — "
            f"if the container is UP but SWIM is still rejoining, report PARTIAL not NOT_RESOLVED. "
            f"Report: RESOLVED / PARTIAL / NOT_RESOLVED with specific evidence values."
        )
    if tool == "stop_container":
        container = args.get("container", "unknown")
        return (
            f"I just stopped container '{container}' ({delay}s ago). "
            f"Verify: (1) is the actuator health DOWN/UNREACHABLE? "
            f"(2) has SWIM marked it as LEFT/DEAD? (3) has it been removed from LB ring and SR? "
            f"Note: SWIM detection takes up to 30s and SR/LB propagation up to 45s after stop — "
            f"if the container is DOWN but gossip is still propagating, report PARTIAL not NOT_RESOLVED. "
            f"Report: RESOLVED / PARTIAL / NOT_RESOLVED with specific evidence values."
        )
    if tool == "deregister_dead_node":
        node = args.get("node_id", "unknown")
        return (
            f"I just deregistered dead node '{node}' from the Service Registry. "
            f"Verify: (1) node absent from SR? (2) node absent from LB ring? "
            f"(3) is error_rate recovering toward < 1%? "
            f"Report: RESOLVED / PARTIAL / NOT_RESOLVED with evidence."
        )
    if tool == "force_swim_rejoin":
        node = args.get("isolated_node", "unknown")
        return (
            f"I just forced SWIM rejoin for node '{node}'. "
            f"Verify: (1) is the node ALIVE in SWIM membership? (2) suspicion timers cleared? "
            f"(3) node back on LB ring and SR? "
            f"Report: RESOLVED / PARTIAL / NOT_RESOLVED with evidence."
        )
    if tool == "trigger_rebalance":
        return (
            "I just triggered a rebalance. "
            "Verify: (1) rebalance status is IN_PROGRESS or COMPLETED? (2) no major latency spike? "
            "(3) node key distribution improving? "
            "Report: RESOLVED / IN_PROGRESS / NOT_RESOLVED with evidence."
        )
    return (
        f"I just executed '{tool}' with args {args}. "
        "Check overall system health: SLO status, node count, error rate, recent errors. "
        "Report: RESOLVED / PARTIAL / NOT_RESOLVED with specific evidence."
    )


def _classify_resolution(answer: str) -> str:
    """Extract RESOLVED / PARTIAL / NOT_RESOLVED / IN_PROGRESS from the answer text."""
    upper = answer.upper()
    if "NOT_RESOLVED" in upper or "FAILED" in upper:
        return "NOT_RESOLVED"
    if "IN_PROGRESS" in upper:
        return "IN_PROGRESS"
    if "PARTIAL" in upper:
        return "PARTIAL"
    if "RESOLVED" in upper:
        return "RESOLVED"
    return "UNKNOWN"


async def _verify_action(proposal: dict, action_record: dict) -> None:
    """Background task: wait for cluster to settle, then verify the action outcome.

    Stores the result in action_record["verification"] so it's visible via
    GET /agent/history and in the dashboard Action History tab.
    """
    tool_name = proposal.get("tool", "")
    delay = VERIFICATION_DELAY.get(tool_name, _DEFAULT_VERIFY_DELAY)

    action_record["verification"] = {
        "status": "pending",
        "scheduled_in_sec": delay,
        "scheduled_at": datetime.now(timezone.utc).isoformat(),
    }

    await asyncio.sleep(delay)

    verify_prompt = _build_verification_prompt(proposal)
    try:
        result = await _run_agent_loop(
            verify_prompt,
            use_act_tools=False,
            source="verification",
            max_rounds=3,
        )
        resolved = _classify_resolution(result["answer"])
        action_record["verification"] = {
            "status": "completed",
            "resolved": resolved,
            "outcome": result["answer"],
            "tool_calls": [tc["tool"] for tc in result.get("tool_calls", [])],
            "checked_at": datetime.now(timezone.utc).isoformat(),
            "delay_sec": delay,
        }
        if resolved == "NOT_RESOLVED":
            action_record["verification"]["escalation_level"] = 1
            logger.warning(
                f"[verification] tool='{tool_name}' NOT_RESOLVED after {delay}s — "
                "escalation_level += 1, re-triggering health check"
            )
            from health import periodic_health_check  # lazy import avoids circular dep
            asyncio.create_task(periodic_health_check())
    except Exception as exc:
        action_record["verification"] = {
            "status": "error",
            "resolved": "UNKNOWN",
            "outcome": f"Verification failed: {exc}",
            "checked_at": datetime.now(timezone.utc).isoformat(),
            "delay_sec": delay,
        }
