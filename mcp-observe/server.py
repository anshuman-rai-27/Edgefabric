"""
MCP Observe Server — EdgeFabric Atlas
Phase 3: Read-only observation tools + Azure VM management tools.

URL priority (highest → lowest):
  1. CLI argument  (--prometheus-url http://...)
  2. Environment variable  (PROMETHEUS_URL=http://...)
  3. Built-in default  (localhost:* for local dev, container names for Docker)

Start examples:
  # Local dev (Docker Compose on localhost)
  python server.py

  # Override one URL
  python server.py --lb-url http://10.0.0.5:8080

  # Azure deployment (all services on different IPs)
  python server.py \\
    --prometheus-url http://52.1.2.3:9090 \\
    --loki-url       http://52.1.2.3:3100 \\
    --lb-url         http://52.140.53.197:8080 \\
    --sr-url         http://10.0.0.4:8090 \\
    --azure-resource-group epm-icmp

  # Via environment variables (same effect, useful in Docker / systemd)
  PROMETHEUS_URL=http://52.1.2.3:9090 python server.py

Port: 8200  (SSE transport)
"""

import argparse
import asyncio
import json
import os
import subprocess
from typing import Any

import httpx
from fastmcp import FastMCP

# ─────────────────────────────────────────────
# CLI argument parsing
# ─────────────────────────────────────────────

def _build_arg_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(
        description="MCP Observe Server — EdgeFabric Atlas",
        formatter_class=argparse.ArgumentDefaultsHelpFormatter,
    )
    # Service URLs
    p.add_argument("--prometheus-url",   default=None, help="Prometheus base URL  [env: PROMETHEUS_URL]")
    p.add_argument("--loki-url",         default=None, help="Loki base URL        [env: LOKI_URL]")
    p.add_argument("--lb-url",           default=None, help="Load Balancer URL    [env: LB_URL]")
    p.add_argument("--sr-url",           default=None, help="Service Registry URL [env: SR_URL]")
    p.add_argument("--cache-node-1-url", default=None, help="Cache Node 1 URL     [env: CACHE_NODE_1_URL]")
    p.add_argument("--cache-node-2-url", default=None, help="Cache Node 2 URL     [env: CACHE_NODE_2_URL]")
    p.add_argument("--cache-node-3-url", default=None, help="Cache Node 3 URL     [env: CACHE_NODE_3_URL]")
    # Azure
    p.add_argument("--azure-resource-group", default=None, help="Azure resource group [env: AZURE_RESOURCE_GROUP]")
    p.add_argument("--azure-subscription",   default=None, help="Azure subscription ID [env: AZURE_SUBSCRIPTION_ID]")
    # Server
    p.add_argument("--host", default="0.0.0.0",  help="Bind host")
    p.add_argument("--port", type=int, default=8200, help="Bind port")
    return p


def _resolve(cli_val: str | None, env_key: str, default: str) -> str:
    """CLI arg > env var > built-in default."""
    if cli_val is not None:
        return cli_val
    return os.getenv(env_key, default)


# Parse args early so module-level constants are correct.
# parse_known_args so FastMCP's own flags don't cause errors.
_args, _ = _build_arg_parser().parse_known_args()

# ─────────────────────────────────────────────
# Resolved configuration
# ─────────────────────────────────────────────

PROMETHEUS_URL = _resolve(_args.prometheus_url,   "PROMETHEUS_URL",   "http://localhost:9090")
LOKI_URL       = _resolve(_args.loki_url,         "LOKI_URL",         "http://localhost:3100")
LB_URL         = _resolve(_args.lb_url,           "LB_URL",           "http://localhost:8080")
SR_URL         = _resolve(_args.sr_url,           "SR_URL",           "http://localhost:8090")
CACHE_NODE_URLS = {
    "node-1": _resolve(_args.cache_node_1_url, "CACHE_NODE_1_URL", "http://localhost:8081"),
    "node-2": _resolve(_args.cache_node_2_url, "CACHE_NODE_2_URL", "http://localhost:8082"),
    "node-3": _resolve(_args.cache_node_3_url, "CACHE_NODE_3_URL", "http://localhost:8083"),
}

# Azure
AZURE_RESOURCE_GROUP = _resolve(
    _args.azure_resource_group, "AZURE_RESOURCE_GROUP", "epm-icmp"
)
AZURE_SUBSCRIPTION_ID = _resolve(
    _args.azure_subscription, "AZURE_SUBSCRIPTION_ID", ""
)

# Known VMs from Jenkinsfile — override at runtime via AZURE_VM_NAMES env var (JSON)
# e.g.  AZURE_VM_NAMES='{"cache-node-1":"MyVM1"}' python server.py
_default_vm_names = {
    "service-registry": "ServiceRegistryVM",
    "load-balancer-1":  "LoadBalancerVM1",
    "load-balancer-2":  "LoadBalancerVM2",
    "cache-node-1":     "CacheNodeVM1",
    "cache-node-2":     "CacheNodeVM2",
    "cache-node-3":     "CacheNodeVM3",
    "rebalance":        "RebalanceVM",
}
try:
    AZURE_VM_NAMES: dict[str, str] = json.loads(
        os.getenv("AZURE_VM_NAMES", json.dumps(_default_vm_names))
    )
except (json.JSONDecodeError, TypeError):
    AZURE_VM_NAMES = _default_vm_names

# SLO targets (from AGENTS.md)
SLO_TARGETS = {
    "p99_read_latency_ms":   100,
    "p99_write_latency_ms":  150,
    "quorum_success_rate":   0.99,
    "error_rate":            0.01,
    "cache_hit_rate":        0.70,
}

HTTP_TIMEOUT = 8.0   # seconds
AZ_CMD_TIMEOUT = 60  # seconds for az cli calls

# Short-lived cache for get_system_overview — avoids firing 7 concurrent HTTP calls
# on every agent invocation (live context fetch + possible LLM tool call in same turn).
# 15 seconds is short enough to stay fresh during an active incident.
_overview_cache: dict = {"data": None, "cached_at": 0.0}
_OVERVIEW_CACHE_TTL = 15.0  # seconds

mcp = FastMCP(
    name="mcp-observe",
    instructions=(
        "Read-only observation tools for the EdgeFabric Atlas distributed cache system. "
        "Use these tools to query metrics, logs, health, SWIM state, and node membership. "
        "All tools are idempotent and cause zero side effects."
    ),
)


# ─────────────────────────────────────────────
# Helper
# ─────────────────────────────────────────────
async def _get(url: str, params: dict | None = None) -> Any:
    async with httpx.AsyncClient(timeout=HTTP_TIMEOUT) as client:
        resp = await client.get(url, params=params)
        resp.raise_for_status()
        return resp.json()


async def _prometheus_query(promql: str) -> Any:
    """Execute an instant PromQL query and return the result list."""
    data = await _get(f"{PROMETHEUS_URL}/api/v1/query", params={"query": promql})
    return data.get("data", {}).get("result", [])


async def _prometheus_query_range(promql: str, start: str, end: str, step: str = "60s") -> Any:
    data = await _get(
        f"{PROMETHEUS_URL}/api/v1/query_range",
        params={"query": promql, "start": start, "end": end, "step": step},
    )
    return data.get("data", {}).get("result", [])


# ─────────────────────────────────────────────
# Tool 1 — Prometheus raw query
# ─────────────────────────────────────────────
@mcp.tool()
async def query_prometheus(promql: str) -> dict:
    """
    Execute any instant PromQL query against the Prometheus API.

    Args:
        promql: A valid PromQL expression, e.g. 'up{job="cache-node-1"}'

    Returns:
        dict with 'results' list (each item has 'metric' labels and 'value').
    """
    try:
        results = await _prometheus_query(promql)
        return {"status": "ok", "query": promql, "results": results}
    except Exception as e:
        return {"status": "error", "query": promql, "error": str(e)}


# ─────────────────────────────────────────────
# Tool 2 — SLO status snapshot
# ─────────────────────────────────────────────
@mcp.tool()
async def get_slo_status() -> dict:
    """
    Return current SLO values for ALL Atlas SLOs compared to their targets.

    Covers: availability/error-rate, P99 read latency, P99 write latency,
    quorum success rate, and cache hit rate.

    Returns:
        dict with each SLO, its current value, target, and whether it is
        currently breaching ('breach': true/false).
    """
    queries = {
        "error_rate": (
            'sum(rate(http_server_requests_seconds_count{job="load-balancer",status=~"5.."}[5m])) / '
            'sum(rate(http_server_requests_seconds_count{job="load-balancer"}[5m]))'
        ),
        "p99_read_latency_ms": (
            'histogram_quantile(0.99, sum by(le) ('
            'rate(lb_operation_duration_seconds_bucket{step="quorum-read"}[5m]))) * 1000'
        ),
        "p99_write_latency_ms": (
            'histogram_quantile(0.99, sum by(le) ('
            'rate(lb_operation_duration_seconds_bucket{step="quorum-write"}[5m]))) * 1000'
        ),
        "quorum_success_rate": (
            'sum(rate(lb_node_call_duration_seconds_count{outcome="success"}[5m])) / '
            'sum(rate(lb_node_call_duration_seconds_count[5m]))'
        ),
        "cache_hit_rate": "cache:hit_ratio:rate5m",
    }

    slo_map = {
        "error_rate":            ("<=", SLO_TARGETS["error_rate"]),
        "p99_read_latency_ms":   ("<=", SLO_TARGETS["p99_read_latency_ms"]),
        "p99_write_latency_ms":  ("<=", SLO_TARGETS["p99_write_latency_ms"]),
        "quorum_success_rate":   (">=", SLO_TARGETS["quorum_success_rate"]),
        "cache_hit_rate":        (">=", SLO_TARGETS["cache_hit_rate"]),
    }

    results = {}
    tasks = {name: _prometheus_query(promql) for name, promql in queries.items()}
    for name, coro in tasks.items():
        try:
            raw = await coro
            value = float(raw[0]["value"][1]) if raw else None
        except Exception:
            value = None

        op, target = slo_map[name]
        if value is None:
            breach = None
            status = "no_data"
        elif op == "<=":
            breach = value > target
            status = "BREACH" if breach else "OK"
        else:
            breach = value < target
            status = "BREACH" if breach else "OK"

        results[name] = {
            "current": round(value, 6) if value is not None else None,
            "target": target,
            "operator": op,
            "status": status,
        }

    overall = "HEALTHY"
    if any(v["status"] == "BREACH" for v in results.values()):
        overall = "DEGRADED"
    elif any(v["status"] == "no_data" for v in results.values()):
        overall = "PARTIAL"

    return {"overall": overall, "slos": results}


# ─────────────────────────────────────────────
# Tool 3 — Service health (Spring Actuator)
# ─────────────────────────────────────────────
@mcp.tool()
async def get_service_health(service: str = "all") -> dict:
    """
    Query Spring Actuator /actuator/health for one or all EdgeFabric services.

    Args:
        service: One of "load-balancer", "service-registry", "cache-node-1",
                 "cache-node-2", "cache-node-3", or "all" (default).

    Returns:
        dict mapping service name to its health status JSON (or error).
    """
    endpoints = {
        "load-balancer":    f"{LB_URL}/actuator/health",
        "service-registry": f"{SR_URL}/actuator/health",
        "cache-node-1":     f"{CACHE_NODE_URLS['node-1']}/actuator/health",
        "cache-node-2":     f"{CACHE_NODE_URLS['node-2']}/actuator/health",
        "cache-node-3":     f"{CACHE_NODE_URLS['node-3']}/actuator/health",
    }

    targets = endpoints if service == "all" else {service: endpoints[service]}

    async def fetch(name: str, url: str):
        try:
            return name, await _get(url)
        except Exception as e:
            return name, {"status": "UNREACHABLE", "error": str(e)}

    results = dict(await asyncio.gather(*[fetch(n, u) for n, u in targets.items()]))
    return results


# ─────────────────────────────────────────────
# Tool 4 — SWIM health per cache node
# ─────────────────────────────────────────────
@mcp.tool()
async def get_swim_health(node: str = "all") -> dict:
    """
    Query SWIM cluster health for one or all cache nodes via GET /swim/health.

    Args:
        node: One of "node-1", "node-2", "node-3", or "all" (default).

    Returns:
        dict mapping node-id to its SWIM health JSON (member count,
        suspicion timers, incarnation number) or error.
    """
    targets = CACHE_NODE_URLS if node == "all" else {node: CACHE_NODE_URLS[node]}

    async def fetch(name: str, url: str):
        try:
            return name, await _get(f"{url}/swim/health")
        except Exception as e:
            return name, {"status": "UNREACHABLE", "error": str(e)}

    return dict(await asyncio.gather(*[fetch(n, u) for n, u in targets.items()]))


# ─────────────────────────────────────────────
# Tool 5 — SWIM member list per cache node
# ─────────────────────────────────────────────
@mcp.tool()
async def get_swim_members(node: str = "all") -> dict:
    """
    Query the full SWIM member list from one or all cache nodes via GET /swim/members.

    Args:
        node: One of "node-1", "node-2", "node-3", or "all" (default).

    Returns:
        dict mapping node-id to its member list (each member has nodeId, state,
        incarnation, address, port).
    """
    targets = CACHE_NODE_URLS if node == "all" else {node: CACHE_NODE_URLS[node]}

    async def fetch(name: str, url: str):
        try:
            return name, await _get(f"{url}/swim/members")
        except Exception as e:
            return name, {"status": "UNREACHABLE", "error": str(e)}

    return dict(await asyncio.gather(*[fetch(n, u) for n, u in targets.items()]))


# ─────────────────────────────────────────────
# Tool 6 — Registered nodes (Load Balancer view)
# ─────────────────────────────────────────────
@mcp.tool()
async def get_lb_registered_nodes() -> dict:
    """
    Fetch the list of nodes currently on the Load Balancer's consistent hash ring.
    Endpoint: GET /cache/registered-nodes on Load Balancer (:8080).

    Returns:
        dict with 'nodes' list and 'count'. Compare with get_sr_registered_nodes()
        to detect ring/registry drift.
    """
    try:
        data = await _get(f"{LB_URL}/cache/registered-nodes")
        nodes = data if isinstance(data, list) else data.get("nodes", data)
        return {"status": "ok", "count": len(nodes) if isinstance(nodes, list) else "unknown", "nodes": nodes}
    except Exception as e:
        return {"status": "error", "error": str(e)}


# ─────────────────────────────────────────────
# Tool 7 — Registered nodes (Service Registry view)
# ─────────────────────────────────────────────
@mcp.tool()
async def get_sr_registered_nodes() -> dict:
    """
    Fetch the list of nodes from the Service Registry's in-memory store.
    Endpoint: GET /registry/nodes/registered-nodes on Service Registry (:8090).

    Returns:
        dict with 'nodes' list and 'count'. Compare with get_lb_registered_nodes()
        to detect ring/registry drift.
    """
    try:
        data = await _get(f"{SR_URL}/registry/nodes/registered-nodes")
        nodes = data if isinstance(data, list) else data.get("nodes", data)
        return {"status": "ok", "count": len(nodes) if isinstance(nodes, list) else "unknown", "nodes": nodes}
    except Exception as e:
        return {"status": "error", "error": str(e)}


# ─────────────────────────────────────────────
# Tool 8 — Node drift detector
# ─────────────────────────────────────────────
@mcp.tool()
async def check_node_drift() -> dict:
    """
    Compare nodes on the Load Balancer hash ring vs nodes in the Service Registry.
    Drift means the LB is routing to nodes the SR has deregistered (or vice versa).

    Returns:
        dict with 'drift_detected' bool, and lists: 'in_lb_only', 'in_sr_only',
        'in_both'. Healthy state: all three nodes in both.
    """
    lb_result = await get_lb_registered_nodes()
    sr_result = await get_sr_registered_nodes()

    def node_ids(data: dict) -> set:
        nodes = data.get("nodes", [])
        if isinstance(nodes, list):
            ids = set()
            for n in nodes:
                if isinstance(n, dict):
                    ids.add(n.get("nodeId") or n.get("id") or str(n))
                else:
                    ids.add(str(n))
            return ids
        return set()

    lb_nodes = node_ids(lb_result)
    sr_nodes = node_ids(sr_result)

    in_both    = lb_nodes & sr_nodes
    in_lb_only = lb_nodes - sr_nodes
    in_sr_only = sr_nodes - lb_nodes

    return {
        "drift_detected": bool(in_lb_only or in_sr_only),
        "in_both":    sorted(in_both),
        "in_lb_only": sorted(in_lb_only),
        "in_sr_only": sorted(in_sr_only),
        "lb_raw":     lb_result,
        "sr_raw":     sr_result,
    }


# ─────────────────────────────────────────────
# Tool 9 — Rebalance status
# ─────────────────────────────────────────────
@mcp.tool()
async def get_rebalance_status() -> dict:
    """
    Fetch the current rebalance status from the Load Balancer.
    Endpoint: GET /internal/rebalance/status on Load Balancer (:8080).

    Returns:
        dict with 'status' (IDLE | IN_PROGRESS | PAUSED), progress metrics,
        and throttle settings. Returns error if endpoint is unavailable.
    """
    try:
        return await _get(f"{LB_URL}/internal/rebalance/status")
    except Exception as e:
        return {"status": "error", "error": str(e)}


# ─────────────────────────────────────────────
# Tool 10 — Per-node call latency from Prometheus
# ─────────────────────────────────────────────
@mcp.tool()
async def get_node_call_latency(window: str = "5m") -> dict:
    """
    Get P50/P95/P99 call latency per cache node instance from Prometheus.
    Uses the lb_node_call_duration_seconds histogram metric.

    Args:
        window: Prometheus rate window, e.g. "5m", "15m", "1h". Default "5m".

    Returns:
        dict mapping instance label to {p50_ms, p95_ms, p99_ms, error_rate}.
    """
    percentiles = {"p50": 0.5, "p95": 0.95, "p99": 0.99}
    results: dict[str, dict] = {}

    for pname, pval in percentiles.items():
        promql = (
            f'histogram_quantile({pval}, sum by(le, instance) '
            f'(rate(lb_node_call_duration_seconds_bucket[{window}]))) * 1000'
        )
        try:
            raw = await _prometheus_query(promql)
            for item in raw:
                inst = item["metric"].get("instance", "unknown")
                val = item["value"][1]
                results.setdefault(inst, {})[f"{pname}_ms"] = round(float(val), 2)
        except Exception as e:
            results.setdefault("_error", {})[pname] = str(e)

    # Add error rate per instance
    err_promql = (
        f'sum by(instance) (rate(lb_node_call_duration_seconds_count'
        f'{{outcome="failure"}}[{window}])) / '
        f'sum by(instance) (rate(lb_node_call_duration_seconds_count[{window}]))'
    )
    try:
        raw = await _prometheus_query(err_promql)
        for item in raw:
            inst = item["metric"].get("instance", "unknown")
            results.setdefault(inst, {})["error_rate"] = round(float(item["value"][1]), 4)
    except Exception:
        pass

    return {"window": window, "nodes": results}


# ─────────────────────────────────────────────
# Tool 11 — Recent logs from Loki
# ─────────────────────────────────────────────
@mcp.tool()
async def get_recent_logs(
    service: str = "all",
    level: str = "all",
    limit: int = 50,
    since_minutes: int = 10,
) -> dict:
    """
    Query Loki for recent log lines from EdgeFabric services.

    Args:
        service: Filter by service name label, e.g. "load-balancer",
                 "service-registry", "cache-node-1", or "all".
        level:   Filter by log level label: "ERROR", "WARN", "INFO", or "all".
        limit:   Max number of log lines to return (default 50, max 200).
        since_minutes: How many minutes back to look (default 10).

    Returns:
        dict with 'lines' list (each line has timestamp, service, level, message)
        and 'total_count'.
    """
    limit = min(limit, 200)

    # Build LogQL selector
    if service != "all" and level != "all":
        log_query = f'{{compose_service="{service}",level="{level}"}}'
    elif service != "all":
        log_query = f'{{compose_service="{service}"}}'
    elif level != "all":
        log_query = f'{{level="{level}"}}'
    else:
        log_query = '{compose_project="edgefabric"}'

    import time
    end_ns   = int(time.time() * 1e9)
    start_ns = int((time.time() - since_minutes * 60) * 1e9)

    try:
        async with httpx.AsyncClient(timeout=HTTP_TIMEOUT) as client:
            resp = await client.get(
                f"{LOKI_URL}/loki/api/v1/query_range",
                params={
                    "query":     log_query,
                    "start":     str(start_ns),
                    "end":       str(end_ns),
                    "limit":     limit,
                    "direction": "backward",
                },
            )
            resp.raise_for_status()
            data = resp.json()

        streams = data.get("data", {}).get("result", [])
        lines = []
        for stream in streams:
            labels = stream.get("stream", {})
            svc    = labels.get("compose_service", labels.get("service_name", "unknown"))
            lvl    = labels.get("level", "")
            for ts, msg in stream.get("values", []):
                lines.append({
                    "timestamp_ns": ts,
                    "service": svc,
                    "level":   lvl,
                    "message": msg,
                })

        # Sort newest first
        lines.sort(key=lambda x: x["timestamp_ns"], reverse=True)
        lines = lines[:limit]

        return {"status": "ok", "total_count": len(lines), "lines": lines}

    except Exception as e:
        return {"status": "error", "error": str(e), "lines": []}


# ─────────────────────────────────────────────
# Tool 12 — Logs by correlation ID
# ─────────────────────────────────────────────
@mcp.tool()
async def get_logs_by_correlation_id(correlation_id: str, since_minutes: int = 30) -> dict:
    """
    Trace a specific request end-to-end across all services using its X-Correlation-ID.
    All three Spring Boot services (LB, Cache Node, Service Registry) propagate
    this ID in MDC, so you can follow one request through the entire system.

    Args:
        correlation_id: The X-Correlation-ID value from the request header or logs.
        since_minutes:  How far back to search (default 30 min).

    Returns:
        dict with 'lines' list sorted by timestamp (oldest first) for request tracing.
    """
    log_query = (
        f'{{compose_project="edgefabric"}} |= "{correlation_id}"'
    )

    import time
    end_ns   = int(time.time() * 1e9)
    start_ns = int((time.time() - since_minutes * 60) * 1e9)

    try:
        async with httpx.AsyncClient(timeout=HTTP_TIMEOUT) as client:
            resp = await client.get(
                f"{LOKI_URL}/loki/api/v1/query_range",
                params={
                    "query":     log_query,
                    "start":     str(start_ns),
                    "end":       str(end_ns),
                    "limit":     200,
                    "direction": "forward",
                },
            )
            resp.raise_for_status()
            data = resp.json()

        streams = data.get("data", {}).get("result", [])
        lines = []
        for stream in streams:
            labels = stream.get("stream", {})
            svc    = labels.get("compose_service", labels.get("service_name", "unknown"))
            for ts, msg in stream.get("values", []):
                lines.append({
                    "timestamp_ns": ts,
                    "service": svc,
                    "message": msg,
                })

        lines.sort(key=lambda x: x["timestamp_ns"])
        return {
            "status": "ok",
            "correlation_id": correlation_id,
            "total_count": len(lines),
            "lines": lines,
        }

    except Exception as e:
        return {"status": "error", "correlation_id": correlation_id, "error": str(e), "lines": []}


# ─────────────────────────────────────────────
# Tool 13 — Error count ranked by service
# ─────────────────────────────────────────────
@mcp.tool()
async def get_error_count_by_service(since_minutes: int = 5) -> dict:
    """
    Count ERROR-level log lines per service in the last N minutes.
    Useful for quickly identifying which service is noisiest.

    Args:
        since_minutes: Look-back window in minutes (default 5).

    Returns:
        dict with 'services' sorted by error count descending.
    """
    log_query = '{compose_project="edgefabric", level="ERROR"}'

    import time
    end_ns   = int(time.time() * 1e9)
    start_ns = int((time.time() - since_minutes * 60) * 1e9)

    try:
        async with httpx.AsyncClient(timeout=HTTP_TIMEOUT) as client:
            resp = await client.get(
                f"{LOKI_URL}/loki/api/v1/query_range",
                params={
                    "query":     log_query,
                    "start":     str(start_ns),
                    "end":       str(end_ns),
                    "limit":     500,
                    "direction": "backward",
                },
            )
            resp.raise_for_status()
            data = resp.json()

        streams = data.get("data", {}).get("result", [])
        counts: dict[str, int] = {}
        for stream in streams:
            labels = stream.get("stream", {})
            svc    = labels.get("compose_service", labels.get("service_name", "unknown"))
            counts[svc] = counts.get(svc, 0) + len(stream.get("values", []))

        ranked = sorted(
            [{"service": k, "error_count": v} for k, v in counts.items()],
            key=lambda x: x["error_count"],
            reverse=True,
        )
        return {"status": "ok", "since_minutes": since_minutes, "services": ranked}

    except Exception as e:
        return {"status": "error", "error": str(e), "services": []}


# ─────────────────────────────────────────────
# Tool 14 — SWIM event logs (gossip / state transitions)
# ─────────────────────────────────────────────
@mcp.tool()
async def get_swim_event_logs(since_minutes: int = 15, limit: int = 50) -> dict:
    """
    Fetch SWIM protocol event log lines (node ALIVE/SUSPECT/DEAD/DEAD_CONFIRMED
    state transitions, gossip piggybacking, probe events) from Loki.

    Args:
        since_minutes: Look-back window in minutes (default 15).
        limit: Max lines to return (default 50).

    Returns:
        dict with 'lines' list sorted newest-first.
    """
    # SWIM logs come from cache-node services
    log_query = (
        '{compose_project="edgefabric"} '
        '|~ "SWIM|SUSPECT|DEAD|ALIVE|incarnation|probe|gossip|rejoin"'
    )

    import time
    end_ns   = int(time.time() * 1e9)
    start_ns = int((time.time() - since_minutes * 60) * 1e9)

    try:
        async with httpx.AsyncClient(timeout=HTTP_TIMEOUT) as client:
            resp = await client.get(
                f"{LOKI_URL}/loki/api/v1/query_range",
                params={
                    "query":     log_query,
                    "start":     str(start_ns),
                    "end":       str(end_ns),
                    "limit":     limit,
                    "direction": "backward",
                },
            )
            resp.raise_for_status()
            data = resp.json()

        streams = data.get("data", {}).get("result", [])
        lines = []
        for stream in streams:
            labels = stream.get("stream", {})
            svc    = labels.get("compose_service", labels.get("service_name", "unknown"))
            for ts, msg in stream.get("values", []):
                lines.append({"timestamp_ns": ts, "service": svc, "message": msg})

        lines.sort(key=lambda x: x["timestamp_ns"], reverse=True)
        lines = lines[:limit]
        return {"status": "ok", "total_count": len(lines), "lines": lines}

    except Exception as e:
        return {"status": "error", "error": str(e), "lines": []}


# ─────────────────────────────────────────────
# Tool 15 — WAL recovery logs
# ─────────────────────────────────────────────
@mcp.tool()
async def get_wal_recovery_logs(since_minutes: int = 60) -> dict:
    """
    Fetch WAL (Write-Ahead Log) recovery event log lines from Loki.
    Useful after a cache node restart to verify data was recovered correctly.

    Args:
        since_minutes: Look-back window in minutes (default 60).

    Returns:
        dict with 'lines' list and 'recovery_detected' bool.
    """
    log_query = '{compose_project="edgefabric"} |~ "WAL|wal|recovery|recover|replay"'

    import time
    end_ns   = int(time.time() * 1e9)
    start_ns = int((time.time() - since_minutes * 60) * 1e9)

    try:
        async with httpx.AsyncClient(timeout=HTTP_TIMEOUT) as client:
            resp = await client.get(
                f"{LOKI_URL}/loki/api/v1/query_range",
                params={
                    "query":     log_query,
                    "start":     str(start_ns),
                    "end":       str(end_ns),
                    "limit":     100,
                    "direction": "backward",
                },
            )
            resp.raise_for_status()
            data = resp.json()

        streams = data.get("data", {}).get("result", [])
        lines = []
        for stream in streams:
            labels = stream.get("stream", {})
            svc    = labels.get("compose_service", labels.get("service_name", "unknown"))
            for ts, msg in stream.get("values", []):
                lines.append({"timestamp_ns": ts, "service": svc, "message": msg})

        lines.sort(key=lambda x: x["timestamp_ns"], reverse=True)
        return {
            "status": "ok",
            "recovery_detected": len(lines) > 0,
            "total_count": len(lines),
            "lines": lines,
        }

    except Exception as e:
        return {"status": "error", "error": str(e), "lines": []}


# ─────────────────────────────────────────────
# Tool 16 — Full system overview (single-call snapshot)
# ─────────────────────────────────────────────
@mcp.tool()
async def get_system_overview() -> dict:
    """
    Return a comprehensive single-call snapshot of the entire EdgeFabric Atlas system.
    This is the primary tool for the Ops Agent's 5-minute health digest.

    Includes:
    - SLO status for all 5 SLOs
    - Health for all 5 services
    - SWIM health for all 3 cache nodes
    - Node count on LB ring vs Service Registry
    - Drift detection (LB ring vs SR)
    - Error count per service (last 5 min)
    - Current rebalance status

    Returns:
        Unified dict suitable for generating a plain-English health digest.
    """
    import time as _time
    now_ts = _time.monotonic()
    if _overview_cache["data"] is not None and now_ts - _overview_cache["cached_at"] < _OVERVIEW_CACHE_TTL:
        return _overview_cache["data"]

    # Run all sub-calls concurrently
    slo, health, swim, lb_nodes, sr_nodes, errors, rebalance, req_rate = await asyncio.gather(
        get_slo_status(),
        get_service_health("all"),
        get_swim_health("all"),
        get_lb_registered_nodes(),
        get_sr_registered_nodes(),
        get_error_count_by_service(since_minutes=5),
        get_rebalance_status(),
        _prometheus_query('sum(rate(lb_operation_duration_seconds_count[5m]))'),
        return_exceptions=True,
    )

    def safe(v):
        return v if not isinstance(v, Exception) else {"error": str(v)}

    slo_data      = safe(slo)
    health_data   = safe(health)
    swim_data     = safe(swim)
    lb_data       = safe(lb_nodes)
    sr_data       = safe(sr_nodes)
    errors_data   = safe(errors)
    rebalance_data= safe(rebalance)

    # Extract request rate (req/s from LB operation timer)
    request_rate_rps = None
    req_rate_data = safe(req_rate)
    if isinstance(req_rate_data, list) and req_rate_data:
        try:
            request_rate_rps = round(float(req_rate_data[0]["value"][1]), 3)
        except (KeyError, IndexError, ValueError, TypeError):
            pass

    # Drift check
    def node_ids(d):
        nodes = d.get("nodes", []) if isinstance(d, dict) else []
        ids = set()
        for n in nodes:
            if isinstance(n, dict):
                ids.add(n.get("nodeId") or n.get("id") or str(n))
            else:
                ids.add(str(n))
        return ids

    lb_ids = node_ids(lb_data)
    sr_ids = node_ids(sr_data)
    drift  = bool((lb_ids - sr_ids) or (sr_ids - lb_ids))

    # SWIM suspicion count + per-node states across all nodes
    total_suspicions = 0
    swim_node_states: dict[str, str] = {}   # e.g. {"node-1": "ALIVE", "node-2": "SUSPECT"}
    if isinstance(swim_data, dict):
        for node_name, node_swim in swim_data.items():
            if isinstance(node_swim, dict):
                total_suspicions += node_swim.get("suspicionTimerCount", 0)
                # Derive state: DEAD if unreachable, SUSPECT if suspicions > 0, else ALIVE
                if node_swim.get("status") == "UNREACHABLE" or "error" in node_swim:
                    swim_node_states[node_name] = "UNREACHABLE"
                elif node_swim.get("suspicionTimerCount", 0) > 0:
                    swim_node_states[node_name] = "SUSPECT"
                else:
                    swim_node_states[node_name] = "ALIVE"

    # Services reachable
    services_up = 0
    if isinstance(health_data, dict):
        for svc_health in health_data.values():
            if isinstance(svc_health, dict) and svc_health.get("status") == "UP":
                services_up += 1

    result = {
        "summary": {
            "services_up":          services_up,
            "services_total":       5,
            "nodes_on_lb_ring":     lb_data.get("count") if isinstance(lb_data, dict) else "unknown",
            "nodes_in_sr":          sr_data.get("count") if isinstance(sr_data, dict) else "unknown",
            "ring_registry_drift":  drift,
            "swim_suspicion_count": total_suspicions,
            "swim_node_states":     swim_node_states,   # per-node: ALIVE/SUSPECT/UNREACHABLE
            "overall_slo_status":   slo_data.get("overall") if isinstance(slo_data, dict) else "unknown",
            "request_rate_rps":     request_rate_rps,  # LB ops/s (None if no traffic yet)
        },
        "slo":          slo_data,
        "health":       health_data,
        "swim":         swim_data,
        "lb_nodes":     lb_data,
        "sr_nodes":     sr_data,
        "error_counts": errors_data,
        "rebalance":    rebalance_data,
    }

    # Cache the result — avoids re-running 7 HTTP calls within the same agent turn
    _overview_cache["data"]      = result
    _overview_cache["cached_at"] = _time.monotonic()
    return result


# ─────────────────────────────────────────────
# Phase 3 — Azure VM tools
# ─────────────────────────────────────────────

def _az(*args: str, timeout: int = AZ_CMD_TIMEOUT) -> dict:
    """
    Run an `az` CLI command and return parsed JSON.
    Raises RuntimeError if the command fails or az is not found.
    """
    subscription_args = (
        ["--subscription", AZURE_SUBSCRIPTION_ID] if AZURE_SUBSCRIPTION_ID else []
    )
    cmd = ["az"] + list(args) + subscription_args
    try:
        result = subprocess.run(
            cmd,
            capture_output=True,
            text=True,
            timeout=timeout,
        )
        if result.returncode != 0:
            raise RuntimeError(result.stderr.strip() or f"az exit code {result.returncode}")
        if result.stdout.strip():
            return json.loads(result.stdout)
        return {}
    except FileNotFoundError:
        raise RuntimeError(
            "Azure CLI (`az`) not found. Install it: https://aka.ms/installazurecliwindows"
        )


def _vm_name(role: str) -> str:
    """Resolve a friendly role name to the actual Azure VM name."""
    return AZURE_VM_NAMES.get(role, role)


# ─────────────────────────────────────────────
# Tool 17 — Azure VM status
# ─────────────────────────────────────────────
@mcp.tool()
async def get_azure_vm_status(vm: str = "all") -> dict:
    """
    Get the power state and provisioning state of Azure VMs in the EdgeFabric
    resource group.

    VMs managed:
      service-registry, load-balancer-1, load-balancer-2,
      cache-node-1, cache-node-2, cache-node-3, rebalance

    Args:
        vm: Friendly role name (e.g. "cache-node-1") or "all" (default).
            Actual Azure VM name is resolved from the AZURE_VM_NAMES mapping.

    Returns:
        dict mapping role → {vm_name, power_state, provisioning_state, location}.
    """
    def _fetch_one(role: str, vm_name: str) -> dict:
        try:
            data = _az(
                "vm", "get-instance-view",
                "-g", AZURE_RESOURCE_GROUP,
                "-n", vm_name,
                "--query",
                "{location:location,provisioningState:provisioningState,"
                "statuses:instanceView.statuses[*].displayStatus}",
                "-o", "json",
            )
            statuses = data.get("statuses", [])
            power = next(
                (s for s in statuses if "PowerState" in s or "running" in s.lower()
                 or "stopped" in s.lower() or "deallocated" in s.lower()),
                None,
            )
            return {
                "vm_name":            vm_name,
                "location":           data.get("location", "unknown"),
                "provisioning_state": data.get("provisioningState", "unknown"),
                "power_state":        power or (statuses[-1] if statuses else "unknown"),
            }
        except Exception as e:
            return {"vm_name": vm_name, "error": str(e)}

    if vm == "all":
        targets = AZURE_VM_NAMES
    else:
        vm_real = _vm_name(vm)
        targets = {vm: vm_real}

    loop = asyncio.get_running_loop()
    results = {}
    for role, vm_name in targets.items():
        results[role] = await loop.run_in_executor(None, _fetch_one, role, vm_name)

    return {"resource_group": AZURE_RESOURCE_GROUP, "vms": results}


# ─────────────────────────────────────────────
# Tool 18 — Start an Azure VM
# ─────────────────────────────────────────────
@mcp.tool()
async def start_azure_vm(vm: str) -> dict:
    """
    Start (power on) an Azure VM in the EdgeFabric resource group.

    Args:
        vm: Friendly role name, one of:
            service-registry, load-balancer-1, load-balancer-2,
            cache-node-1, cache-node-2, cache-node-3, rebalance

    Returns:
        dict with 'status' ("started" | "error") and 'vm_name'.

    Note:
        This is an async start — the VM may take 1–2 minutes to be fully
        reachable. Call get_azure_vm_status() to poll readiness.
    """
    vm_name = _vm_name(vm)
    def _start():
        _az("vm", "start", "-g", AZURE_RESOURCE_GROUP, "-n", vm_name)
        return "started"

    try:
        loop = asyncio.get_running_loop()
        status = await loop.run_in_executor(None, _start)
        return {"status": status, "vm": vm, "vm_name": vm_name,
                "resource_group": AZURE_RESOURCE_GROUP,
                "note": "VM is starting. Poll get_azure_vm_status() for readiness."}
    except Exception as e:
        return {"status": "error", "vm": vm, "vm_name": vm_name, "error": str(e)}


# ─────────────────────────────────────────────
# Tool 19 — Stop (deallocate) an Azure VM
# ─────────────────────────────────────────────
@mcp.tool()
async def stop_azure_vm(vm: str) -> dict:
    """
    Stop and deallocate an Azure VM (no billing for compute while deallocated).

    Args:
        vm: Friendly role name, one of:
            service-registry, load-balancer-1, load-balancer-2,
            cache-node-1, cache-node-2, cache-node-3, rebalance

    Returns:
        dict with 'status' ("stopped" | "error") and 'vm_name'.
    """
    vm_name = _vm_name(vm)
    def _stop():
        _az("vm", "deallocate", "-g", AZURE_RESOURCE_GROUP, "-n", vm_name)
        return "stopped"

    try:
        loop = asyncio.get_running_loop()
        status = await loop.run_in_executor(None, _stop)
        return {"status": status, "vm": vm, "vm_name": vm_name,
                "resource_group": AZURE_RESOURCE_GROUP}
    except Exception as e:
        return {"status": "error", "vm": vm, "vm_name": vm_name, "error": str(e)}


# ─────────────────────────────────────────────
# Tool 20 — Get Azure VM IPs (public + private)
# ─────────────────────────────────────────────
@mcp.tool()
async def get_azure_vm_ips(vm: str = "all") -> dict:
    """
    Retrieve the public and private IP addresses of one or all EdgeFabric Azure VMs.
    Useful to build correct service URLs for Azure deployments.

    Args:
        vm: Friendly role name (e.g. "load-balancer-1") or "all" (default).

    Returns:
        dict mapping role → {vm_name, public_ip, private_ip}.
    """
    def _fetch_ips(role: str, vm_name: str) -> dict:
        try:
            data = _az(
                "vm", "show", "-g", AZURE_RESOURCE_GROUP, "-n", vm_name,
                "--show-details",
                "--query", "{publicIps:publicIps, privateIps:privateIps}",
                "-o", "json",
            )
            return {
                "vm_name":    vm_name,
                "public_ip":  data.get("publicIps", "").strip(),
                "private_ip": data.get("privateIps", "").strip(),
            }
        except Exception as e:
            return {"vm_name": vm_name, "error": str(e)}

    targets = AZURE_VM_NAMES if vm == "all" else {vm: _vm_name(vm)}

    loop = asyncio.get_running_loop()
    results = {}
    for role, vm_name in targets.items():
        results[role] = await loop.run_in_executor(None, _fetch_ips, role, vm_name)

    return {"resource_group": AZURE_RESOURCE_GROUP, "vms": results}


# ─────────────────────────────────────────────
# Tool 21 — Azure cluster health (VMs + services)
# ─────────────────────────────────────────────
@mcp.tool()
async def get_azure_cluster_health() -> dict:
    """
    Combined Azure cluster check: VM power states + Spring Actuator health for
    each role. One call to understand the full Azure deployment at a glance.

    Returns:
        dict with 'vms' (power state per VM) and 'services' (actuator health).
        Includes 'overall': "HEALTHY" | "DEGRADED" | "PARTIAL".
    """
    vm_status_task   = get_azure_vm_status("all")
    service_health_task = get_service_health("all")

    vm_status, service_health = await asyncio.gather(
        vm_status_task, service_health_task, return_exceptions=True
    )

    def safe(v):
        return v if not isinstance(v, Exception) else {"error": str(v)}

    vms_data = safe(vm_status).get("vms", {})
    svc_data = safe(service_health)

    # Count healthy services
    services_up = sum(
        1 for v in svc_data.values()
        if isinstance(v, dict) and v.get("status") == "UP"
    ) if isinstance(svc_data, dict) else 0

    # Count running VMs
    vms_running = sum(
        1 for v in vms_data.values()
        if isinstance(v, dict) and "running" in str(v.get("power_state", "")).lower()
    )
    total_vms = len(vms_data)

    if services_up == 5 and vms_running == total_vms:
        overall = "HEALTHY"
    elif services_up == 0 or vms_running == 0:
        overall = "DOWN"
    else:
        overall = "DEGRADED"

    return {
        "overall":       overall,
        "services_up":   services_up,
        "services_total": 5,
        "vms_running":   vms_running,
        "vms_total":     total_vms,
        "vms":           vms_data,
        "services":      svc_data,
    }


# ─────────────────────────────────────────────
# Task-004 — Tool 22: Cache capacity snapshot
# ─────────────────────────────────────────────
@mcp.tool()
async def get_cache_capacity(node: str = "all") -> dict:
    """
    Return cache capacity utilisation for one or all cache nodes.

    For each target node, queries cache_node_entries_total, cache_node_capacity_max,
    and cache_node_evictions_total from Prometheus using asyncio.gather.
    Computes fill_pct = entries / capacity * 100.
    Identifies pressure_nodes where fill_pct >= 80.

    Args:
        node: One of "node-1", "node-2", "node-3", or "all" (default).

    Returns:
        dict with 'status', 'nodes' mapping node-name to capacity details,
        and 'pressure_nodes' list of node names at >= 80% fill.
    """
    try:
        entries_raw, size_bytes_raw, evictions_raw = await asyncio.gather(
            _prometheus_query("cache_store_size"),
            _prometheus_query("cache_store_bytes"),
            _prometheus_query("sum by(instance) (cache_evictions_total)"),
        )

        def _index_by_instance(results: list) -> dict[str, float]:
            out: dict[str, float] = {}
            for item in results:
                inst = item["metric"].get("instance", item["metric"].get("node", "unknown"))
                try:
                    out[inst] = float(item["value"][1])
                except (KeyError, IndexError, ValueError):
                    pass
            return out

        entries_map    = _index_by_instance(entries_raw)
        size_bytes_map = _index_by_instance(size_bytes_raw)
        evictions_map  = _index_by_instance(evictions_raw)

        all_nodes = set(entries_map) | set(size_bytes_map)
        nodes_out: dict[str, dict] = {}
        pressure_nodes: list[str] = []

        for node_name in sorted(all_nodes):
            entries     = entries_map.get(node_name, 0.0)
            size_bytes  = size_bytes_map.get(node_name, 0.0)
            evictions_total = evictions_map.get(node_name, 0.0)

            nodes_out[node_name] = {
                "entries":         entries,
                "size_bytes":      size_bytes,
                "fill_pct":        None,  # no max capacity metric exposed by cache nodes
                "evictions_total": evictions_total,
            }

        return {
            "status":         "ok",
            "nodes":          nodes_out,
            "pressure_nodes": pressure_nodes,
        }
    except Exception as e:
        return {"status": "error", "error": str(e), "nodes": {}, "pressure_nodes": []}


# ─────────────────────────────────────────────
# Task-004 — Tool 23: Eviction metrics
# ─────────────────────────────────────────────
@mcp.tool()
async def get_eviction_metrics(node: str = "all") -> dict:
    """
    Return eviction-rate metrics for one or all cache nodes.

    Queries cache_node_evictions_total rate(5m), cache_node_entries_total,
    and jvm_cache_miss_total rate(1m) from Prometheus using asyncio.gather.
    Computes eviction_ratio = evictions_per_sec / entries (if entries > 0, else 0).

    Args:
        node: One of "node-1", "node-2", "node-3", or "all" (default).

    Returns:
        dict with 'status' and 'nodes' mapping node-name to eviction metrics.
    """
    try:
        evictions_rate_raw, entries_raw, miss_rate_raw = await asyncio.gather(
            _prometheus_query("sum by(instance) (rate(cache_evictions_total[5m]))"),
            _prometheus_query("cache_store_size"),
            _prometheus_query('rate(cache_operations_total{operation="read",result="miss"}[1m])'),
        )

        def _index_by_instance(results: list) -> dict[str, float]:
            out: dict[str, float] = {}
            for item in results:
                inst = item["metric"].get("instance", item["metric"].get("node", "unknown"))
                try:
                    val = float(item["value"][1])
                    out[inst] = out.get(inst, 0.0) + val
                except (KeyError, IndexError, ValueError):
                    pass
            return out

        def _index_dominant_reason(results: list) -> dict[str, str]:
            """Return the eviction reason (lru/ttl) with the highest rate per instance."""
            by_inst: dict[str, dict[str, float]] = {}
            for item in results:
                inst   = item["metric"].get("instance", "unknown")
                reason = item["metric"].get("reason", "unknown")
                try:
                    val = float(item["value"][1])
                    by_inst.setdefault(inst, {})[reason] = val
                except (KeyError, IndexError, ValueError):
                    pass
            return {
                inst: max(reasons, key=reasons.get)
                for inst, reasons in by_inst.items()
                if reasons
            }

        # Re-query with reason label to detect dominant eviction policy
        evictions_by_reason_raw = await _prometheus_query(
            "rate(cache_evictions_total[5m])"
        )

        evictions_rate_map = _index_by_instance(evictions_rate_raw)
        entries_map        = _index_by_instance(entries_raw)
        miss_rate_map      = _index_by_instance(miss_rate_raw)
        policy_map         = _index_dominant_reason(evictions_by_reason_raw)

        all_nodes = set(evictions_rate_map) | set(entries_map) | set(miss_rate_map)
        nodes_out: dict[str, dict] = {}

        for node_name in sorted(all_nodes):
            evictions_per_sec = round(evictions_rate_map.get(node_name, 0.0), 6)
            entries           = entries_map.get(node_name, 0.0)
            miss_rate         = round(miss_rate_map.get(node_name, 0.0), 6)
            eviction_ratio    = round(evictions_per_sec / entries, 6) if entries > 0 else 0.0
            active_policy     = policy_map.get(node_name, "none")

            nodes_out[node_name] = {
                "evictions_per_sec": evictions_per_sec,
                "eviction_ratio":    eviction_ratio,
                "miss_rate":         miss_rate,
                "active_policy":     active_policy,
            }

        return {"status": "ok", "nodes": nodes_out}
    except Exception as e:
        return {"status": "error", "error": str(e), "nodes": {}}


# ─────────────────────────────────────────────
# Task-005 — Tool 24: TTL expiry statistics
# ─────────────────────────────────────────────
@mcp.tool()
async def get_ttl_expiry_stats(node: str = "all") -> dict:
    """
    Return TTL expiry statistics for one or all cache nodes.

    Queries cache_node_ttl_expiry_total rate(1m) for the per-second expiry rate.
    Also queries per-bucket TTL distribution (0-1m, 1-5m, 5-60m, 60m+) and
    derives a stale_entry_estimate from entries with short remaining TTL.

    Args:
        node: One of "node-1", "node-2", "node-3", or "all" (default).

    Returns:
        dict with 'status' and 'nodes' mapping node-name to TTL metrics including
        expiry_rate, bucket_distribution, and stale_entry_estimate.
    """
    try:
        expiry_rate_raw, expiry_total_raw = await asyncio.gather(
            _prometheus_query("rate(cache_ttl_expired_total[1m])"),
            _prometheus_query("cache_ttl_expired_total"),
        )

        def _index(results: list) -> dict[str, float]:
            out: dict[str, float] = {}
            for item in results:
                inst = item["metric"].get("instance", item["metric"].get("node", "unknown"))
                try:
                    out[inst] = float(item["value"][1])
                except (KeyError, IndexError, ValueError):
                    pass
            return out

        expiry_rate_map  = _index(expiry_rate_raw)
        expiry_total_map = _index(expiry_total_raw)

        all_nodes = set(expiry_rate_map) | set(expiry_total_map)
        nodes_out: dict[str, dict] = {}

        for node_name in sorted(all_nodes):
            expiry_rate  = round(expiry_rate_map.get(node_name, 0.0), 6)
            expiry_total = int(expiry_total_map.get(node_name, 0.0))

            nodes_out[node_name] = {
                "expiry_rate":           expiry_rate,
                "expiry_total":          expiry_total,
                "bucket_distribution":   None,  # TTL histogram not exposed by cache nodes
                "stale_entry_estimate":  None,
            }

        return {"status": "ok", "nodes": nodes_out}
    except Exception as e:
        return {"status": "error", "error": str(e), "nodes": {}}


# ─────────────────────────────────────────────
# Task-005 — Tool 25: Cache hit-rate trend
# ─────────────────────────────────────────────
@mcp.tool()
async def get_cache_hit_rate_trend() -> dict:
    """
    Return the current cache hit-rate with trend analysis over 5-minute and 1-hour windows.

    Queries rate(cache_node_hits_total[5m]) at three points: now, offset 5m, offset 1h.
    Computes delta_5m = current - offset_5m and delta_1h = current - offset_1h.
    Classifies trend as:
      'improving'  if delta_5m > 0.01
      'degrading'  if delta_5m < -0.01
      'stable'     otherwise

    Returns:
        dict with 'status', 'current_hit_rate', 'delta_5m', 'delta_1h', and 'trend'.
    """
    try:
        current_raw, offset_5m_raw, offset_1h_raw = await asyncio.gather(
            _prometheus_query("cache:hit_ratio:rate5m"),
            _prometheus_query("cache:hit_ratio:rate5m offset 5m"),
            _prometheus_query("cache:hit_ratio:rate5m offset 1h"),
        )

        def _scalar(results: list) -> float | None:
            """Sum across all instances to get a fleet-wide rate."""
            if not results:
                return None
            total = 0.0
            for item in results:
                try:
                    total += float(item["value"][1])
                except (KeyError, IndexError, ValueError):
                    pass
            return total

        current     = _scalar(current_raw)
        offset_5m   = _scalar(offset_5m_raw)
        offset_1h   = _scalar(offset_1h_raw)

        delta_5m = round(current - offset_5m, 6) if (current is not None and offset_5m is not None) else None
        delta_1h = round(current - offset_1h, 6) if (current is not None and offset_1h is not None) else None

        if delta_5m is None:
            trend = "stable"
        elif delta_5m > 0.01:
            trend = "improving"
        elif delta_5m < -0.01:
            trend = "degrading"
        else:
            trend = "stable"

        return {
            "status":           "ok",
            "current_hit_rate": round(current, 6) if current is not None else None,
            "delta_5m":         delta_5m,
            "delta_1h":         delta_1h,
            "trend":            trend,
        }
    except Exception as e:
        return {
            "status": "error",
            "error":  str(e),
            "trend":  "stable",
            "current_hit_rate": None,
            "delta_5m": None,
            "delta_1h": None,
        }


# ─────────────────────────────────────────────
# Task-006 — Tool 26: MQTT health
# ─────────────────────────────────────────────

# MQTT broker host resolved from env or default (load-balancer host for Docker Compose)
MQTT_HOST = os.getenv("MQTT_HOST", "mosquitto")
MQTT_PORT = int(os.getenv("MQTT_PORT", "1883"))


@mcp.tool()
async def get_mqtt_health() -> dict:
    """
    Check the health of the MQTT broker and the Load Balancer MQTT subscriber.

    Performs:
    1. TCP connect check to MQTT_HOST:1883 with a 3-second timeout.
    2. Prometheus query for mqtt_subscriber_active{service='load-balancer-service'}.
    3. Prometheus query for sr_to_lb_delivery_lag_ms gauge.

    Returns:
        dict with 'status', 'tcp_connected' (bool), 'subscriber_active' (bool),
        'delivery_lag_ms' (float or None), and 'summary' (human-readable string).
    """
    tcp_connected = False
    subscriber_active = False
    delivery_lag_ms = None

    # TCP connectivity check
    try:
        reader, writer = await asyncio.wait_for(
            asyncio.open_connection(MQTT_HOST, MQTT_PORT),
            timeout=3.0,
        )
        tcp_connected = True
        writer.close()
        try:
            await writer.wait_closed()
        except Exception:
            pass
    except (asyncio.TimeoutError, ConnectionRefusedError, OSError):
        tcp_connected = False

    # Prometheus metrics (best-effort — don't fail the whole tool on Prometheus error)
    try:
        sub_raw, lag_raw = await asyncio.gather(
            _prometheus_query("mqtt_subscriber_active{service='load-balancer-service'}"),
            _prometheus_query("sr_to_lb_delivery_lag_ms"),
        )

        if sub_raw:
            try:
                subscriber_active = bool(int(float(sub_raw[0]["value"][1])))
            except (KeyError, IndexError, ValueError):
                subscriber_active = False

        if lag_raw:
            try:
                delivery_lag_ms = round(float(lag_raw[0]["value"][1]), 3)
            except (KeyError, IndexError, ValueError):
                delivery_lag_ms = None
    except Exception:
        pass

    # Human-readable summary
    if tcp_connected and subscriber_active:
        summary = "MQTT broker reachable; subscriber active"
    elif tcp_connected and not subscriber_active:
        summary = "MQTT broker reachable but subscriber inactive — LB may not receive SR events"
    else:
        summary = "MQTT broker unreachable — node registration events will not propagate to LB"

    return {
        "status":            "ok",
        "tcp_connected":     tcp_connected,
        "subscriber_active": subscriber_active,
        "delivery_lag_ms":   delivery_lag_ms,
        "summary":           summary,
    }


# ─────────────────────────────────────────────
# Task-007 — Tool 27: Per-node JVM memory usage
# ─────────────────────────────────────────────
@mcp.tool()
async def get_node_memory_usage(node: str = "all") -> dict:
    """
    Return JVM heap memory usage and GC pause totals for one or all cache nodes.

    Queries jvm_memory_used_bytes{area='heap'}, jvm_memory_max_bytes{area='heap'},
    and jvm_gc_pause_seconds_sum using asyncio.gather.
    Computes heap_used_pct = used / max * 100.

    Args:
        node: One of "node-1", "node-2", "node-3", or "all" (default).

    Returns:
        dict with 'status' and 'nodes' mapping node-name to memory metrics:
        heap_used_mb, heap_max_mb, heap_used_pct, gc_pause_sum_sec.
    """
    try:
        heap_used_raw, heap_max_raw, gc_pause_raw = await asyncio.gather(
            _prometheus_query("sum by(instance) (jvm_memory_used_bytes{area='heap'})"),
            _prometheus_query("sum by(instance) (jvm_memory_max_bytes{area='heap'} > 0)"),
            _prometheus_query("sum by(instance) (jvm_gc_pause_seconds_sum)"),
        )

        def _index(results: list) -> dict[str, float]:
            out: dict[str, float] = {}
            for item in results:
                inst = item["metric"].get("instance", item["metric"].get("node", "unknown"))
                try:
                    out[inst] = float(item["value"][1])
                except (KeyError, IndexError, ValueError):
                    pass
            return out

        used_map     = _index(heap_used_raw)
        max_map      = _index(heap_max_raw)
        gc_pause_map = _index(gc_pause_raw)

        all_nodes = set(used_map) | set(max_map) | set(gc_pause_map)
        nodes_out: dict[str, dict] = {}

        for node_name in sorted(all_nodes):
            used_bytes = used_map.get(node_name, 0.0)
            max_bytes  = max_map.get(node_name, 0.0)
            heap_used_pct = round(used_bytes / max_bytes * 100, 2) if max_bytes > 0 else 0.0

            nodes_out[node_name] = {
                "heap_used_mb":    round(used_bytes / (1024 * 1024), 2),
                "heap_max_mb":     round(max_bytes  / (1024 * 1024), 2),
                "heap_used_pct":   heap_used_pct,
                "gc_pause_sum_sec": round(gc_pause_map.get(node_name, 0.0), 6),
            }

        return {"status": "ok", "nodes": nodes_out}
    except Exception as e:
        return {"status": "error", "error": str(e), "nodes": {}}


# ─────────────────────────────────────────────
# Task-007 — Tool 28: WAL size per cache node
# ─────────────────────────────────────────────
@mcp.tool()
async def get_wal_size(node: str = "all") -> dict:
    """
    Return WAL (Write-Ahead Log) size and estimated recovery time per cache node.

    Calls GET /wal/status on one or all cache nodes using the existing _get() helper.
    Parses size_mb and entry_count from each node's response.

    Estimated recovery time uses a constant of 0.1 ms per WAL entry:
    # estimate assumes avg_replay_latency from rolling window; inaccurate under current load

    Args:
        node: One of "node-1", "node-2", "node-3", or "all" (default).

    Returns:
        dict with 'status' and 'nodes' mapping node-name to WAL metrics:
        size_mb, entry_count, estimated_recovery_sec.
        Per-node failures are captured as error entries without aborting the full call.
    """
    return {
        "status": "not_available",
        "reason": "WAL is not instrumented on cache nodes — /wal/status endpoint not implemented and no WAL Prometheus metrics are exposed.",
        "nodes":  {},
    }


# ─────────────────────────────────────────────
# Entrypoint
# ─────────────────────────────────────────────
if __name__ == "__main__":
    host = _args.host
    port = _args.port

    print(f"""
╔══════════════════════════════════════════════════════╗
║           MCP Observe Server — Phase 3               ║
╠══════════════════════════════════════════════════════╣
║  Prometheus : {PROMETHEUS_URL:<38}║
║  Loki       : {LOKI_URL:<38}║
║  LB         : {LB_URL:<38}║
║  SR         : {SR_URL:<38}║
║  Cache nodes: {', '.join(CACHE_NODE_URLS.values()):<38}║
║  Azure RG   : {AZURE_RESOURCE_GROUP:<38}║
╠══════════════════════════════════════════════════════╣
║  Listening  : http://{host}:{port:<32}║
╚══════════════════════════════════════════════════════╝
Override URLs: CLI args (--lb-url ...) or env vars (LB_URL=...)
""")

    mcp.run(transport="sse", host=host, port=port)

