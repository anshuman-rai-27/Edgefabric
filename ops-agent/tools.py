"""Tool-set definitions and filtering for each trigger mode.

health_check → all OBSERVE + 3 core ACT tools (lowest-risk only)
alert        → all OBSERVE + all ACT tools (or alert_type-filtered subset via ALERT_TYPE_TOOL_SETS)
chat         → all OBSERVE + all ACT tools
verification → all OBSERVE only
"""

import logging
from typing import Optional

from providers.base import ToolDefinition
from tool_descriptions import TOOL_LLM_DESCRIPTIONS

logger = logging.getLogger(__name__)


def _mcp_tools_to_definitions(tools, max_tools: int = 30) -> list[ToolDefinition]:
    """Convert MCP tools to provider-agnostic ToolDefinition list.

    Uses TOOL_LLM_DESCRIPTIONS overrides when available — short, routing-
    optimised descriptions written for the LLM, not the server's verbose docstrings.
    """
    return [
        ToolDefinition(
            name=t.name,
            description=TOOL_LLM_DESCRIPTIONS.get(t.name) or (t.description or "")[:300],
            parameters=t.inputSchema if t.inputSchema else {},
        )
        for t in tools[:max_tools]
    ]


# ACT tool names allowed in health_check mode (lowest-risk remediation only)
HEALTH_CHECK_ACT_TOOLS = frozenset({
    "force_swim_rejoin",
    "deregister_dead_node",
    "restart_container",
})

# Per-alert-type tool subsets.
# Each entry maps an alert_type label (from Prometheus/Alertmanager) to the
# exact observe and act tool names the LLM should see for that alert.
# Narrows token spend and prevents the LLM selecting tools irrelevant to the
# specific failure mode being investigated.
ALERT_TYPE_TOOL_SETS: dict[str, dict[str, list[str]]] = {
    "capacity_pressure": {
        "observe": [
            "get_cache_capacity",
            "get_eviction_metrics",
            "get_ttl_expiry_stats",
            "get_cache_hit_rate_trend",
            "get_node_memory_usage",
            "get_system_overview",
            "query_prometheus",
        ],
        "act": [
            "flush_expired_ttl",
            "set_cache_capacity_limit",
            "restart_container",
            "drain_node",
        ],
    },
    "swim_failure": {
        "observe": [
            "get_swim_health",
            "get_swim_event_logs",
            "get_system_overview",
            "get_recent_logs",
        ],
        "act": [
            "restart_container",
            "drain_node",
            "update_lb_config",
        ],
    },
    "latency_breach": {
        "observe": [
            "get_system_overview",
            "query_prometheus",
            "get_recent_logs",
            "get_cache_hit_rate_trend",
            "get_swim_health",        # required by system prompt before proposing restart_container
            "get_node_call_latency",  # latency evidence for diagnosis
        ],
        "act": [
            "restart_container",
            "update_lb_config",
            "drain_node",
        ],
    },
    "node_drift": {
        "observe": [
            "get_swim_health",
            "get_system_overview",
            "get_recent_logs",
        ],
        "act": [
            "update_lb_config",
            "restart_container",
        ],
    },
    "error_spike": {
        "observe": [
            "get_system_overview",
            "get_recent_logs",
            "query_prometheus",
        ],
        "act": [
            "restart_container",
            "set_log_level",
        ],
    },
    "mqtt_failure": {
        "observe": [
            "get_mqtt_health",
            "get_recent_logs",
            "get_swim_health",
        ],
        "act": [
            "restart_container",
        ],
    },
    "memory_pressure": {
        "observe": [
            "get_node_memory_usage",
            "get_system_overview",
            "get_recent_logs",
        ],
        "act": [
            "restart_container",
            "set_log_level",
            "drain_node",
        ],
    },
}


def _filter_tools_for_source(
    observe_tools: list,
    act_tools: list,
    source: str,
    alert_type: Optional[str] = None,
) -> list[ToolDefinition]:
    """Build the ToolDefinition list the LLM sees for this trigger mode.

    When alert_type matches a key in ALERT_TYPE_TOOL_SETS, both tool lists are
    narrowed to only those named in the per-type allow-lists. Tool names in the
    config that are absent from the live list are skipped with a WARNING so
    misconfigured entries don't cause a KeyError at runtime.
    """
    if alert_type is not None and alert_type in ALERT_TYPE_TOOL_SETS:
        allowed = ALERT_TYPE_TOOL_SETS[alert_type]
        allowed_obs: set[str] = set(allowed["observe"])
        allowed_act: set[str] = set(allowed["act"])

        live_obs_names = {t.name for t in observe_tools}
        live_act_names = {t.name for t in act_tools}

        for name in allowed_obs:
            if name not in live_obs_names:
                logger.warning(
                    f"[filter_tools] configured tool '{name}' not found in live tool list — skipping"
                )
        for name in allowed_act:
            if name not in live_act_names:
                logger.warning(
                    f"[filter_tools] configured tool '{name}' not found in live tool list — skipping"
                )

        obs_defs = _mcp_tools_to_definitions(
            [t for t in observe_tools if t.name in allowed_obs]
        )
        act_defs = _mcp_tools_to_definitions(
            [t for t in act_tools if t.name in allowed_act]
        )
        return obs_defs + act_defs

    # Fallback: full tool-set logic (backward compatible)
    obs_defs = _mcp_tools_to_definitions(observe_tools)

    if source == "health_check":
        act_defs = _mcp_tools_to_definitions(
            [t for t in act_tools if t.name in HEALTH_CHECK_ACT_TOOLS]
        )
    else:
        # alert / chat / verification (verification has no act_tools anyway)
        act_defs = _mcp_tools_to_definitions(act_tools)

    return obs_defs + act_defs
