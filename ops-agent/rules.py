"""Trigger-rule evaluator functions and TRIGGER_RULES registry.

Each rule receives the raw snapshot dict (keyed from get_system_overview)
and returns a TriggerEvent if the rule fires, or None if it does not.
All functions use safe .get() access with defaults and are wrapped in
try/except so a bad snapshot value never crashes the evaluation loop.
"""

from typing import Optional

from models import TriggerEvent


def rule_slo_breach(snapshot: dict) -> Optional[TriggerEvent]:
    """Fire when the cluster-wide SLO availability/latency check has failed."""
    try:
        slo_status = snapshot.get("summary", {}).get("overall_slo_status", "HEALTHY")
        if slo_status != "HEALTHY":
            return TriggerEvent(
                rule_name="rule_slo_breach",
                alert_type="latency_breach",
                severity="critical",
                message=f"SLO status: {slo_status}",
                snapshot_values={"overall_slo_status": slo_status},
            )
    except Exception:
        pass
    return None


def rule_swim_suspicion(snapshot: dict) -> Optional[TriggerEvent]:
    """Fire when any node has a non-zero SWIM suspicion counter."""
    try:
        suspicions = snapshot.get("summary", {}).get("swim_suspicion_count", 0)
        if suspicions > 0:
            return TriggerEvent(
                rule_name="rule_swim_suspicion",
                alert_type="swim_failure",
                severity="warning",
                message=f"SWIM suspicion count: {suspicions}",
                snapshot_values={"swim_suspicion_count": suspicions},
            )
    except Exception:
        pass
    return None


def rule_node_drift(snapshot: dict) -> Optional[TriggerEvent]:
    """Fire when LB ring and Service Registry node membership are out of sync."""
    try:
        if snapshot.get("summary", {}).get("ring_registry_drift", False):
            return TriggerEvent(
                rule_name="rule_node_drift",
                alert_type="node_drift",
                severity="warning",
                message="LB/SR node membership drift detected",
                snapshot_values={"ring_registry_drift": True},
            )
    except Exception:
        pass
    return None


def rule_error_spike(snapshot: dict) -> Optional[TriggerEvent]:
    """Fire when total cluster error count exceeds the configurable threshold."""
    try:
        error_services = snapshot.get("error_counts", {}).get("services", [])
        total_errors = sum(
            s.get("error_count", 0) for s in error_services if isinstance(s, dict)
        )
        threshold = 50
        if total_errors > threshold:
            return TriggerEvent(
                rule_name="rule_error_spike",
                alert_type="error_spike",
                severity="warning",
                message=f"Error spike detected: {total_errors} errors (threshold: {threshold})",
                snapshot_values={"total_errors": total_errors},
            )
    except Exception:
        pass
    return None


def rule_capacity_pressure(snapshot: dict) -> Optional[TriggerEvent]:
    """Fire when any cache node fill_pct reaches or exceeds 85%."""
    try:
        nodes = snapshot.get("nodes", {})
        for node_name, node_data in nodes.items():
            fill_pct = node_data.get("fill_pct", 0) if isinstance(node_data, dict) else 0
            if fill_pct >= 85:
                return TriggerEvent(
                    rule_name="rule_capacity_pressure",
                    alert_type="capacity_pressure",
                    severity="warning",
                    message=f"Node {node_name} fill_pct={fill_pct:.1f}% (threshold: 85%)",
                    snapshot_values={"node": node_name, "fill_pct": fill_pct},
                )
    except Exception:
        pass
    return None


def rule_eviction_spike(snapshot: dict) -> Optional[TriggerEvent]:
    """Fire when any node's eviction_ratio exceeds 0.1 (10% of entries evicted/sec)."""
    try:
        nodes = snapshot.get("eviction_nodes", {})
        for node_name, node_data in nodes.items():
            eviction_ratio = node_data.get("eviction_ratio", 0) if isinstance(node_data, dict) else 0
            if eviction_ratio > 0.1:
                return TriggerEvent(
                    rule_name="rule_eviction_spike",
                    alert_type="capacity_pressure",
                    severity="warning",
                    message=f"Eviction spike on {node_name}: ratio={eviction_ratio:.3f}",
                    snapshot_values={"node": node_name, "eviction_ratio": eviction_ratio},
                )
    except Exception:
        pass
    return None


def rule_ttl_stall(snapshot: dict) -> Optional[TriggerEvent]:
    try:
        nodes = snapshot.get("ttl_nodes", {})
        for node_name, node_data in nodes.items():
            if isinstance(node_data, dict):
                expiry_rate = node_data.get("expiry_rate", 1.0)
                stale = node_data.get("stale_entry_estimate", 0)
                if stale > 500 and expiry_rate < 0.01:
                    return TriggerEvent(
                        rule_name="rule_ttl_stall",
                        alert_type="capacity_pressure",
                        severity="warning",
                        message=f"TTL sweep stalled on {node_name}: stale={stale}, expiry_rate={expiry_rate}",
                        snapshot_values={"node": node_name, "stale_entry_estimate": stale, "expiry_rate": expiry_rate},
                    )
    except Exception:
        pass
    return None


def rule_hit_rate_degradation(snapshot: dict) -> Optional[TriggerEvent]:
    try:
        trend = snapshot.get("cache_hit_rate_trend", {})
        if isinstance(trend, dict) and trend.get("trend") == "degrading":
            delta = trend.get("delta_5m", 0)
            return TriggerEvent(
                rule_name="rule_hit_rate_degradation",
                alert_type="capacity_pressure",
                severity="warning",
                message=f"Cache hit rate degrading (delta_5m={delta:.4f})",
                snapshot_values={"trend": "degrading", "delta_5m": delta},
            )
    except Exception:
        pass
    return None


def rule_mqtt_failure(snapshot: dict) -> Optional[TriggerEvent]:
    try:
        mqtt = snapshot.get("mqtt_health", {})
        if isinstance(mqtt, dict):
            if not mqtt.get("tcp_connected", True) or not mqtt.get("subscriber_active", True):
                return TriggerEvent(
                    rule_name="rule_mqtt_failure",
                    alert_type="mqtt_failure",
                    severity="critical",
                    message=f"MQTT failure: tcp_connected={mqtt.get('tcp_connected')}, subscriber_active={mqtt.get('subscriber_active')}",
                    snapshot_values=mqtt,
                )
    except Exception:
        pass
    return None


def rule_memory_pressure(snapshot: dict) -> Optional[TriggerEvent]:
    try:
        nodes = snapshot.get("memory_nodes", {})
        for node_name, node_data in nodes.items():
            if isinstance(node_data, dict):
                heap_pct = node_data.get("heap_used_pct", 0)
                if heap_pct > 85:
                    return TriggerEvent(
                        rule_name="rule_memory_pressure",
                        alert_type="memory_pressure",
                        severity="warning",
                        message=f"JVM heap pressure on {node_name}: {heap_pct:.1f}%",
                        snapshot_values={"node": node_name, "heap_used_pct": heap_pct},
                    )
    except Exception:
        pass
    return None


def rule_wal_growth(snapshot: dict) -> Optional[TriggerEvent]:
    try:
        nodes = snapshot.get("wal_nodes", {})
        for node_name, node_data in nodes.items():
            if isinstance(node_data, dict):
                size_mb = node_data.get("size_mb", 0)
                if size_mb > 200:  # pre-warning threshold (500 MB is the hard block)
                    return TriggerEvent(
                        rule_name="rule_wal_growth",
                        alert_type="swim_failure",
                        severity="warning",
                        message=f"WAL growing on {node_name}: {size_mb:.1f} MB (threshold: 200 MB)",
                        snapshot_values={"node": node_name, "size_mb": size_mb},
                    )
    except Exception:
        pass
    return None


def rule_rebalance_stall(snapshot: dict) -> Optional[TriggerEvent]:
    try:
        rebal = snapshot.get("rebalance", {})
        if not isinstance(rebal, dict):
            return None
        rebal_status = rebal.get("status", "IDLE")
        rebalance_active = rebal_status not in ("IDLE", "error")
        rebalance_duration_sec = rebal.get("elapsedSeconds", rebal.get("duration_sec", 0))
        stall_threshold = 300
        if rebalance_active and rebalance_duration_sec > stall_threshold:
            return TriggerEvent(
                rule_name="rule_rebalance_stall",
                alert_type="latency_breach",
                severity="warning",
                message=f"Rebalance stalled: active for {rebalance_duration_sec}s (threshold: {stall_threshold}s)",
                snapshot_values={"rebalance_duration_sec": rebalance_duration_sec},
            )
    except Exception:
        pass
    return None


TRIGGER_RULES: list[dict] = [
    {"name": "rule_slo_breach",           "alert_type": "latency_breach",    "severity": "critical", "fn": rule_slo_breach},
    {"name": "rule_swim_suspicion",       "alert_type": "swim_failure",      "severity": "warning",  "fn": rule_swim_suspicion},
    {"name": "rule_node_drift",           "alert_type": "node_drift",        "severity": "warning",  "fn": rule_node_drift},
    {"name": "rule_error_spike",          "alert_type": "error_spike",       "severity": "warning",  "fn": rule_error_spike},
    {"name": "rule_capacity_pressure",    "alert_type": "capacity_pressure", "severity": "warning",  "fn": rule_capacity_pressure},
    {"name": "rule_eviction_spike",       "alert_type": "capacity_pressure", "severity": "warning",  "fn": rule_eviction_spike},
    {"name": "rule_ttl_stall",            "alert_type": "capacity_pressure", "severity": "warning",  "fn": rule_ttl_stall},
    {"name": "rule_hit_rate_degradation", "alert_type": "capacity_pressure", "severity": "warning",  "fn": rule_hit_rate_degradation},
    {"name": "rule_mqtt_failure",         "alert_type": "mqtt_failure",      "severity": "critical", "fn": rule_mqtt_failure},
    {"name": "rule_memory_pressure",      "alert_type": "memory_pressure",   "severity": "warning",  "fn": rule_memory_pressure},
    {"name": "rule_wal_growth",           "alert_type": "swim_failure",      "severity": "warning",  "fn": rule_wal_growth},
    {"name": "rule_rebalance_stall",      "alert_type": "latency_breach",    "severity": "warning",  "fn": rule_rebalance_stall},
]
