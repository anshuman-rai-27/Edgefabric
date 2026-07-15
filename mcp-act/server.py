"""
MCP Act Server — EdgeFabric Atlas
Phase 3: Gated action server exposing remediation and configuration tools.

SECURITY MODEL:
  • Every tool has a dry_run flag (default True).
    dry_run=True  → returns ActionProposal describing what WOULD happen (zero side effects).
    dry_run=False → executes for real (only after receiving explicit human approval).
  • Azure VM actions are disabled by default. Set AZURE_VM_ACTIONS_ENABLED=true to unlock.
  • Docker socket is bind-mounted read-only into this container.

ACCESS MODEL (security enforced at NETWORK layer, not port-hiding):
  ┌─ Local (docker-compose) ──────────────────────────────────────────────┐
  │  Ops Agent on HOST machine  →  http://localhost:8300                  │
  │  Ops Agent container        →  http://mcp-act:8300  (same network)    │
  └───────────────────────────────────────────────────────────────────────┘
  ┌─ Azure deployment ────────────────────────────────────────────────────┐
  │  Ops Agent co-located (same VM)   →  http://localhost:8300            │
  │  Ops Agent on other VM (same VNet)→  http://<this-vm-private-ip>:8300 │
  │  Azure NSG rule: allow TCP 8300 inbound from VNet CIDR, deny 0.0.0.0 │
  └───────────────────────────────────────────────────────────────────────┘

URL priority (highest → lowest):
  1. CLI argument  (--sr-url http://...)
  2. Environment variable  (SR_URL=http://...)
  3. Built-in default  (localhost:* for local dev, container names for Docker)

Start examples:
  python server.py                                          # local dev defaults
  python server.py --sr-url http://10.0.0.4:8090           # override one URL
  SR_URL=http://10.0.0.4:8090 python server.py             # via env var
  AZURE_VM_ACTIONS_ENABLED=true python server.py           # unlock Azure VM tools

Port: 8300  (SSE transport)
"""

import argparse
import asyncio
import json
import logging
import os
import subprocess
from dataclasses import dataclass, field, asdict
from typing import Any

import docker as docker_sdk
import httpx
from fastmcp import FastMCP

logger = logging.getLogger(__name__)

# ─────────────────────────────────────────────
# CLI argument parsing
# ─────────────────────────────────────────────

def _build_arg_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(
        description="MCP Act Server — EdgeFabric Atlas (gated action tools)",
        formatter_class=argparse.ArgumentDefaultsHelpFormatter,
    )
    p.add_argument("--sr-url",           default=None, help="Service Registry URL      [env: SR_URL]")
    p.add_argument("--lb-url",           default=None, help="Load Balancer URL         [env: LB_URL]")
    p.add_argument("--rebalance-url",    default=None, help="Rebalance Service URL     [env: REBALANCE_URL]")
    p.add_argument("--cache-node-1-url", default=None, help="Cache Node 1 base URL    [env: CACHE_NODE_1_URL]")
    p.add_argument("--cache-node-2-url", default=None, help="Cache Node 2 base URL    [env: CACHE_NODE_2_URL]")
    p.add_argument("--cache-node-3-url", default=None, help="Cache Node 3 base URL    [env: CACHE_NODE_3_URL]")
    p.add_argument("--docker-socket",    default=None, help="Docker socket path        [env: DOCKER_SOCKET]")
    # Azure
    p.add_argument("--azure-resource-group",   default=None, help="Azure resource group [env: AZURE_RESOURCE_GROUP]")
    p.add_argument("--azure-subscription",     default=None, help="Azure subscription ID [env: AZURE_SUBSCRIPTION_ID]")
    p.add_argument("--azure-vm-actions-enabled", action="store_true", default=False,
                   help="Unlock Azure VM start/stop (env: AZURE_VM_ACTIONS_ENABLED)")
    p.add_argument("--deploy-mode", default=None,
                   choices=["local", "azure"],
                   help="Deployment mode: 'local' uses Docker socket, "
                        "'azure' uses az vm run-command for remote container restarts "
                        "[env: DEPLOY_MODE, default: local]")
    # Server
    p.add_argument("--host", default="0.0.0.0", help="Bind host")
    p.add_argument("--port", type=int, default=8300, help="Bind port")
    return p


def _resolve(cli_val: str | None, env_key: str, default: str) -> str:
    if cli_val is not None:
        return cli_val
    return os.getenv(env_key, default)


_args, _ = _build_arg_parser().parse_known_args()

# ─────────────────────────────────────────────
# Resolved configuration
# ─────────────────────────────────────────────

SR_URL         = _resolve(_args.sr_url,           "SR_URL",           "http://localhost:8090")
LB_URL         = _resolve(_args.lb_url,           "LB_URL",           "http://localhost:8080")
REBALANCE_URL  = _resolve(_args.rebalance_url,    "REBALANCE_URL",    "http://localhost:8085")
DOCKER_SOCKET  = _resolve(_args.docker_socket,    "DOCKER_SOCKET",    "/var/run/docker.sock")

CACHE_NODE_URLS: dict[str, str] = {
    "node-1": _resolve(_args.cache_node_1_url, "CACHE_NODE_1_URL", "http://localhost:8081"),
    "node-2": _resolve(_args.cache_node_2_url, "CACHE_NODE_2_URL", "http://localhost:8082"),
    "node-3": _resolve(_args.cache_node_3_url, "CACHE_NODE_3_URL", "http://localhost:8083"),
}

# Map friendly role names → Docker container names
_default_container_names = {
    "load-balancer":    "load-balancer",
    "service-registry": "service-registry",
    "cache-node-1":     "cache-node-1",
    "cache-node-2":     "cache-node-2",
    "cache-node-3":     "cache-node-3",
    "rebalance":        "rebalance-service",
    "mosquitto":        "mosquitto",
    # Aliases: STATIC_SYSTEM_PROMPT tells the LLM to use "node-1/2/3" for ACT tools,
    # but Docker containers are named "cache-node-1/2/3". These aliases bridge the gap.
    "node-1":           "cache-node-1",
    "node-2":           "cache-node-2",
    "node-3":           "cache-node-3",
}
try:
    CONTAINER_NAMES: dict[str, str] = json.loads(
        os.getenv("CONTAINER_NAMES", json.dumps(_default_container_names))
    )
except (json.JSONDecodeError, TypeError):
    CONTAINER_NAMES = _default_container_names

# Azure
AZURE_RESOURCE_GROUP = _resolve(
    _args.azure_resource_group, "AZURE_RESOURCE_GROUP", "epm-icmp"
)
AZURE_SUBSCRIPTION_ID = _resolve(
    _args.azure_subscription, "AZURE_SUBSCRIPTION_ID", ""
)
AZURE_VM_ACTIONS_ENABLED: bool = (
    _args.azure_vm_actions_enabled
    or os.getenv("AZURE_VM_ACTIONS_ENABLED", "false").lower() == "true"
)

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

# ── Deploy mode ────────────────────────────────────────────────────────────
# local  → restart_container uses local Docker socket (docker-compose)
# azure  → restart_container uses `az vm run-command` to reach the correct remote VM
#
# Auto-detect: if AZURE_VM_ACTIONS_ENABLED=true, default to 'azure'.
# Override explicitly with --deploy-mode or DEPLOY_MODE env var.
DEPLOY_MODE: str = _resolve(
    _args.deploy_mode, "DEPLOY_MODE",
    "azure" if AZURE_VM_ACTIONS_ENABLED else "local"
)

# ── Container-role → Azure VM name mapping (used only in DEPLOY_MODE=azure) ──
# Each container runs on a specific Azure VM. mcp-act uses az vm run-command
# to restart containers on any VM in the cluster, not just the local one.
#
# Matches the Jenkinsfile deployment topology:
#   mosquitto + service-registry  →  ServiceRegistryVM
#   load-balancer                 →  LoadBalancerVM1  (primary; LB2 has the same container)
#   cache-node-1                  →  CacheNodeVM1
#   cache-node-2                  →  CacheNodeVM2
#   cache-node-3                  →  CacheNodeVM3
#   rebalance-service             →  RebalanceVM
#
# Override via CONTAINER_TO_VM env var (JSON) if your topology differs.
_default_container_to_vm = {
    "load-balancer":    "LoadBalancerVM1",
    "service-registry": "ServiceRegistryVM",
    "mosquitto":        "ServiceRegistryVM",
    "cache-node-1":     "CacheNodeVM1",
    "cache-node-2":     "CacheNodeVM2",
    "cache-node-3":     "CacheNodeVM3",
    "rebalance-service": "RebalanceVM",
}
try:
    CONTAINER_TO_VM: dict[str, str] = json.loads(
        os.getenv("CONTAINER_TO_VM", json.dumps(_default_container_to_vm))
    )
except (json.JSONDecodeError, TypeError):
    CONTAINER_TO_VM = _default_container_to_vm

HTTP_TIMEOUT   = 10.0
AZ_CMD_TIMEOUT = 60

# ─────────────────────────────────────────────
# ActionProposal — dry-run response model
# ─────────────────────────────────────────────

@dataclass
class ActionProposal:
    """
    Returned by every tool when dry_run=True.
    The Ops Agent presents this to the human before requesting approval.
    """
    action:          str          # Human-readable name of the action
    target:          str          # What system / component is affected
    what:            str          # What this action does in plain English
    expected_outcome: str         # What the system state should look like after execution
    risk_level:      str          # "🟢 Minimal" | "🟡 Low" | "🟠 Medium" | "🔴 High"
    rollback:        str          # Steps to reverse if the action makes things worse
    api_call:        str          # Exact HTTP method + URL that will be called
    request_body:    dict | None  # Request body that will be sent (None = no body)
    dry_run:         bool = True


def _proposal(
    action: str,
    target: str,
    what: str,
    expected_outcome: str,
    risk_level: str,
    rollback: str,
    api_call: str,
    request_body: dict | None = None,
) -> dict:
    return asdict(ActionProposal(
        action=action,
        target=target,
        what=what,
        expected_outcome=expected_outcome,
        risk_level=risk_level,
        rollback=rollback,
        api_call=api_call,
        request_body=request_body,
    ))


# ─────────────────────────────────────────────
# HTTP helper
# ─────────────────────────────────────────────

async def _http(method: str, url: str, json_body: dict | None = None,
                params: dict | None = None) -> dict:
    async with httpx.AsyncClient(timeout=HTTP_TIMEOUT) as c:
        resp = await c.request(method, url, json=json_body, params=params)
        resp.raise_for_status()
        try:
            return resp.json()
        except Exception:
            return {"raw": resp.text, "status_code": resp.status_code}


# ─────────────────────────────────────────────
# Docker CLI helper (works on Windows + Linux)
# ─────────────────────────────────────────────

def _docker_client() -> docker_sdk.DockerClient:
    """Return a Docker SDK client connected to the configured socket."""
    return docker_sdk.DockerClient(base_url=f"unix://{DOCKER_SOCKET}")


def _docker_stop(container_name: str, wait_seconds: int = 10) -> dict:
    """Stop a container via the Docker Python SDK (API-version-agnostic)."""
    logger.info("docker_stop: container=%s timeout=%ds", container_name, wait_seconds)
    try:
        client = _docker_client()
        container = client.containers.get(container_name)
        container.stop(timeout=wait_seconds)
        client.close()
        logger.info("docker_stop: %s stopped OK", container_name)
        return {"status_code": 204, "body": container_name}
    except docker_sdk.errors.NotFound:
        logger.error("docker_stop: container '%s' not found", container_name)
        return {"status_code": 404, "error": f"Container '{container_name}' not found"}
    except Exception as e:
        logger.error("docker_stop: %s failed: %s", container_name, e)
        return {"status_code": 500, "error": str(e)}


def _docker_start(container_name: str) -> dict:
    """Start a stopped container via the Docker Python SDK."""
    logger.info("docker_start: container=%s", container_name)
    try:
        client = _docker_client()
        container = client.containers.get(container_name)
        container.start()
        client.close()
        logger.info("docker_start: %s started OK", container_name)
        return {"status_code": 204, "body": container_name}
    except docker_sdk.errors.NotFound:
        logger.error("docker_start: container '%s' not found", container_name)
        return {"status_code": 404, "error": f"Container '{container_name}' not found"}
    except Exception as e:
        logger.error("docker_start: %s failed: %s", container_name, e)
        return {"status_code": 500, "error": str(e)}


def _docker_restart(container_name: str, wait_seconds: int = 10) -> dict:
    """Restart a container via the Docker Python SDK."""
    logger.info("docker_restart: container=%s timeout=%ds", container_name, wait_seconds)
    try:
        client = _docker_client()
        container = client.containers.get(container_name)
        container.restart(timeout=wait_seconds)
        client.close()
        logger.info("docker_restart: %s restarted OK", container_name)
        return {"status_code": 200, "body": container_name}
    except docker_sdk.errors.NotFound:
        logger.error("docker_restart: container '%s' not found", container_name)
        return {"status_code": 404, "error": f"Container '{container_name}' not found"}
    except Exception as e:
        logger.error("docker_restart: %s failed: %s", container_name, e)
        return {"status_code": 500, "error": str(e)}


# ─────────────────────────────────────────────
# Azure CLI helper
# ─────────────────────────────────────────────

# Azure Service Principal credentials (for non-interactive auth in deployment)
AZURE_SP_CLIENT_ID     = os.getenv("AZURE_SP_CLIENT_ID", "")
AZURE_SP_CLIENT_SECRET = os.getenv("AZURE_SP_CLIENT_SECRET", "")
AZURE_SP_TENANT_ID     = os.getenv("AZURE_SP_TENANT_ID", "")

_az_logged_in = False

def _az_ensure_login():
    """Login with service principal if credentials are set and not already logged in."""
    global _az_logged_in
    if _az_logged_in:
        return
    if AZURE_SP_CLIENT_ID and AZURE_SP_CLIENT_SECRET and AZURE_SP_TENANT_ID:
        cmd = [
            "az", "login", "--service-principal",
            "-u", AZURE_SP_CLIENT_ID,
            "-p", AZURE_SP_CLIENT_SECRET,
            "--tenant", AZURE_SP_TENANT_ID,
        ]
        result = subprocess.run(cmd, capture_output=True, text=True, timeout=30)
        if result.returncode != 0:
            raise RuntimeError(f"Azure SP login failed: {result.stderr.strip()}")
        _az_logged_in = True


def _az(*args: str) -> dict:
    _az_ensure_login()
    sub_args = (["--subscription", AZURE_SUBSCRIPTION_ID]
                if AZURE_SUBSCRIPTION_ID else [])
    cmd = ["az"] + list(args) + sub_args
    try:
        result = subprocess.run(cmd, capture_output=True, text=True, timeout=AZ_CMD_TIMEOUT)
        if result.returncode != 0:
            raise RuntimeError(result.stderr.strip() or f"az exit code {result.returncode}")
        return json.loads(result.stdout) if result.stdout.strip() else {}
    except FileNotFoundError:
        raise RuntimeError("Azure CLI (`az`) not found. Install: https://aka.ms/installazurecliwindows")


# ─────────────────────────────────────────────
# MCP Server
# ─────────────────────────────────────────────

mcp = FastMCP(
    name="mcp-act",
    instructions=(
        "Gated action server for EdgeFabric Atlas. "
        "All tools default to dry_run=True which returns an ActionProposal "
        "with zero side effects. Only set dry_run=False after receiving explicit "
        "human approval. Never call destructive tools without approval."
    ),
)

# ═══════════════════════════════════════════════════════════════════
#  TOOL 1 — Deregister a dead node from Service Registry
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def deregister_dead_node(
    node_id: str,
    dry_run: bool = True,
) -> dict:
    """
    Remove a dead cache node from the Service Registry.
    After deregistration the Load Balancer will stop routing requests to it
    (via MQTT event) and the consistent-hash ring will rebalance.

    Risk: 🟡 Low — only removes a node that is already dead/unreachable.
    Use when: SWIM has declared a node DEAD and it is no longer coming back,
              or the LB ring shows a node that does not exist.

    Args:
        node_id: The SWIM node ID to remove (e.g. "node-2").
        dry_run: True → return ActionProposal only (default). False → execute.
    """
    url = f"{SR_URL}/registry/nodes/deregister"
    body = [{"nodeId": node_id}]

    if dry_run:
        return _proposal(
            action="Deregister Dead Node",
            target=f"Service Registry ({SR_URL})",
            what=(
                f"Send DELETE {url} with body [{{'nodeId': '{node_id}'}}]. "
                f"This removes '{node_id}' from the SR in-memory store. "
                "SR will publish a NODE_REMOVED MQTT event which the Load Balancer "
                "subscribes to — it will remove the node from the consistent hash ring."
            ),
            expected_outcome=(
                f"Node '{node_id}' no longer appears in GET /registry/nodes/registered-nodes. "
                "LB ring shrinks by 1 node. Replication factor may drop below 3 temporarily "
                "until a new node is registered."
            ),
            risk_level="🟡 Low",
            rollback=(
                f"Re-register the node: POST {SR_URL}/registry/nodes/register "
                f"with the node's details. Or restart the cache-node container — "
                "it self-registers on startup."
            ),
            api_call=f"DELETE {url}",
            request_body={"nodes": body},
        )

    result = await _http("DELETE", url, json_body=body)
    return {"status": "executed", "action": "deregister_dead_node",
            "node_id": node_id, "response": result}


# ═══════════════════════════════════════════════════════════════════
#  TOOL 2 — Force SWIM rejoin for an isolated node
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def force_swim_rejoin(
    isolated_node: str,
    seed_node: str = "node-1",
    dry_run: bool = True,
) -> dict:
    """
    Force an isolated cache node to rejoin the SWIM cluster by sending a JOIN
    request to a seed node on its behalf.

    Risk: 🟡 Low — JOIN is idempotent; an already-healthy node ignores it.
    Use when: A cache node shows 0 active SWIM members (singleton state),
              or its suspicion timers are stuck, or it was partitioned.

    Args:
        isolated_node: The node ID of the isolated node (e.g. "node-2").
        seed_node:     The healthy seed node to send the JOIN to (default "node-1").
        dry_run:       True → return ActionProposal only. False → execute.
    """
    if isolated_node not in CACHE_NODE_URLS:
        return {"error": f"Unknown node: {isolated_node}. Valid: {list(CACHE_NODE_URLS)}"}
    if seed_node not in CACHE_NODE_URLS:
        return {"error": f"Unknown seed: {seed_node}. Valid: {list(CACHE_NODE_URLS)}"}

    isolated_url = CACHE_NODE_URLS[isolated_node]
    seed_url     = CACHE_NODE_URLS[seed_node]
    join_url     = f"{seed_url}/swim/join"

    # Parse host and default swim/http ports from the node URL
    from urllib.parse import urlparse
    parsed      = urlparse(isolated_url)
    node_host   = parsed.hostname
    http_port   = parsed.port or 8081
    swim_port   = http_port + 1000   # convention: swim port = http + 1000 (e.g. 8081→9081)

    body = {
        "nodeId":   isolated_node,
        "address":  node_host,
        "swimPort": swim_port,
        "httpPort": http_port,
    }

    if dry_run:
        return _proposal(
            action="Force SWIM Rejoin",
            target=f"Seed node {seed_node} ({seed_url})",
            what=(
                f"POST {join_url} with the identity of '{isolated_node}' "
                f"(address={node_host}, swimPort={swim_port}, httpPort={http_port}). "
                "The seed node will add it to its membership list and gossip the ALIVE "
                "update to all other members. The isolated node's SWIM engine will "
                "receive the gossip on its next probe cycle and rejoin."
            ),
            expected_outcome=(
                f"Node '{isolated_node}' appears as ALIVE in GET /swim/members on all nodes "
                "within 2–3 probe cycles (~3–5 seconds). Suspicion timers for this node "
                "should clear. Node re-registers with SR and LB adds it back to ring."
            ),
            risk_level="🟡 Low",
            rollback=(
                "No rollback needed — JOIN is idempotent. If the node fails to rejoin, "
                f"restart the container: restart_container(container='{isolated_node}')."
            ),
            api_call=f"POST {join_url}",
            request_body=body,
        )

    result = await _http("POST", join_url, json_body=body)
    return {"status": "executed", "action": "force_swim_rejoin",
            "isolated_node": isolated_node, "seed_node": seed_node, "response": result}


# ═══════════════════════════════════════════════════════════════════
#  TOOL 3 — Toggle MDC tracing on Load Balancer
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def toggle_tracing(
    enabled: bool,
    dry_run: bool = True,
) -> dict:
    """
    Enable or disable MDC correlation ID injection on the Load Balancer
    without a restart. When enabled, every request gets an X-Correlation-ID
    header that flows through to all cache nodes for cross-service log tracing.

    Risk: 🟢 Minimal — no data loss, no service interruption, reversible instantly.
    Use when: Investigating a specific request flow (enable), or under extreme
              load where log I/O is a bottleneck (disable).

    Args:
        enabled: True to enable tracing, False to disable.
        dry_run: True → return ActionProposal only. False → execute.
    """
    url   = f"{LB_URL}/actuator/tracing"
    state = "ENABLED" if enabled else "DISABLED"
    body  = {"enabled": enabled}

    if dry_run:
        return _proposal(
            action=f"Toggle Tracing → {state}",
            target=f"Load Balancer ({LB_URL})",
            what=(
                f"POST {url} with body {body}. "
                "The LB's TracingToggleEndpoint will update TracingProperties.enabled "
                "in-memory without restart. The TraceIdFilter checks this flag on every "
                "inbound request to decide whether to inject X-Correlation-ID into MDC."
            ),
            expected_outcome=(
                f"GET {url} will return {{\"enabled\": {str(enabled).lower()}}}. "
                + ("All requests will carry X-Correlation-ID for cross-service log correlation."
                   if enabled else
                   "Tracing overhead removed. Log entries will not have correlationId field.")
            ),
            risk_level="🟢 Minimal",
            rollback=f"Call toggle_tracing(enabled={not enabled}) to reverse instantly.",
            api_call=f"POST {url}",
            request_body=body,
        )

    result = await _http("POST", url, json_body=body)
    return {"status": "executed", "action": "toggle_tracing",
            "enabled": enabled, "response": result}


# ═══════════════════════════════════════════════════════════════════
#  TOOL 4 — Trigger rebalance
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def trigger_rebalance(dry_run: bool = True) -> dict:
    """
    Trigger a data rebalance across cache nodes via the Rebalance Service.
    The coordinator migrates keys from over-loaded nodes to under-loaded ones
    according to the current consistent hash ring topology.

    Risk: 🟠 Medium — increases inter-node HTTP traffic during migration.
                      Write latency may increase slightly while rebalance runs.
    Use when: A node was added or removed and the hash ring is unbalanced,
              or after a sustained period of high eviction rate on some nodes.

    Args:
        dry_run: True → return ActionProposal only. False → execute.
    """
    url = f"{REBALANCE_URL}/internal/rebalance/start"

    if dry_run:
        return _proposal(
            action="Trigger Rebalance",
            target=f"Rebalance Service ({REBALANCE_URL})",
            what=(
                f"POST {url} (no body). The RebalanceCoordinator will compute "
                "the new key distribution using the current consistent hash ring "
                "and begin migrating keys from source to target nodes. Migration "
                "is throttled by the configured delay (see adjust_rebalance_throttle)."
            ),
            expected_outcome=(
                "GET /internal/rebalance/status returns status=IN_PROGRESS. "
                "Keys redistribute across nodes. After completion, status=IDLE "
                "and cache hit rates should equalise across all nodes."
            ),
            risk_level="🟠 Medium",
            rollback=(
                "Call control_rebalance(action='cancel') to stop mid-migration. "
                "Partially migrated keys will remain on both source and target nodes "
                "until TTL expiry — data is not lost, just duplicated temporarily."
            ),
            api_call=f"POST {url}",
            request_body=None,
        )

    result = await _http("POST", url)
    return {"status": "executed", "action": "trigger_rebalance", "response": result}


# ═══════════════════════════════════════════════════════════════════
#  TOOL 5 — Pause / Resume / Cancel rebalance
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def control_rebalance(
    action: str,
    dry_run: bool = True,
) -> dict:
    """
    Pause, resume, or cancel an in-progress rebalance operation.

    Risk: 🟡 Low — pausing/resuming is safe. Cancel leaves partial migration
                    (no data loss, keys on both source and target until TTL).
    Use when:
      pause  — cluster is under high load and rebalance is making it worse.
      resume — after load drops, continue the paused migration.
      cancel — node topology changed again; start fresh after stabilisation.

    Args:
        action:  One of "pause", "resume", "cancel".
        dry_run: True → return ActionProposal only. False → execute.
    """
    valid = {"pause", "resume", "cancel"}
    if action not in valid:
        return {"error": f"Invalid action '{action}'. Must be one of: {sorted(valid)}"}

    url = f"{REBALANCE_URL}/internal/rebalance/{action}"

    effects = {
        "pause":  ("Rebalance coordinator pauses after current batch. "
                   "In-flight migrations complete; no new batches start."),
        "resume": "Rebalance coordinator resumes from where it paused.",
        "cancel": ("Rebalance stops immediately. Keys already migrated stay on target. "
                   "Source keys remain until eviction/TTL. Status returns to IDLE."),
    }
    risks = {"pause": "🟡 Low", "resume": "🟡 Low", "cancel": "🟡 Low"}

    if dry_run:
        return _proposal(
            action=f"Rebalance: {action.capitalize()}",
            target=f"Rebalance Service ({REBALANCE_URL})",
            what=f"POST {url} (no body). {effects[action]}",
            expected_outcome=(
                f"GET /internal/rebalance/status returns "
                f"status={'PAUSED' if action == 'pause' else 'IN_PROGRESS' if action == 'resume' else 'IDLE'}."
            ),
            risk_level=risks[action],
            rollback={
                "pause":  "Call control_rebalance(action='resume') to continue.",
                "resume": "Call control_rebalance(action='pause') to pause again.",
                "cancel": "Call trigger_rebalance() to start a fresh rebalance.",
            }[action],
            api_call=f"POST {url}",
            request_body=None,
        )

    result = await _http("POST", url)
    return {"status": "executed", "action": f"rebalance_{action}", "response": result}


# ═══════════════════════════════════════════════════════════════════
#  TOOL 6 — Adjust rebalance throttle
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def adjust_rebalance_throttle(
    delay_ms: int,
    dry_run: bool = True,
) -> dict:
    """
    Adjust the per-batch delay (milliseconds) between rebalance migration batches.
    Higher delay = slower rebalance, less impact on live traffic.
    Lower delay  = faster rebalance, more inter-node HTTP traffic.

    Risk: 🟡 Low — only affects migration speed, not data correctness.
    Use when: Rebalance is causing latency spikes (increase delay_ms)
              or you want to complete the rebalance faster (decrease delay_ms).

    Args:
        delay_ms: New inter-batch delay in milliseconds. Recommended: 50–2000.
        dry_run:  True → return ActionProposal only. False → execute.
    """
    if delay_ms < 0:
        return {"error": "delay_ms must be ≥ 0"}

    url = f"{REBALANCE_URL}/internal/rebalance/throttle"

    if dry_run:
        return _proposal(
            action="Adjust Rebalance Throttle",
            target=f"Rebalance Service ({REBALANCE_URL})",
            what=(
                f"PUT {url}?delayMs={delay_ms}. Updates MigrationThrottler.delayMs "
                f"to {delay_ms}ms. Takes effect on the next batch boundary — "
                "no restart required."
            ),
            expected_outcome=(
                f"GET /internal/rebalance/status shows currentDelayMs={delay_ms}. "
                + ("Rebalance will slow down — less inter-node traffic." if delay_ms > 500
                   else "Rebalance will complete faster — more inter-node traffic.")
            ),
            risk_level="🟡 Low",
            rollback=f"Call adjust_rebalance_throttle(delay_ms=<previous_value>) to restore.",
            api_call=f"PUT {url}?delayMs={delay_ms}",
            request_body=None,
        )

    result = await _http("PUT", url, params={"delayMs": delay_ms})
    return {"status": "executed", "action": "adjust_rebalance_throttle",
            "delay_ms": delay_ms, "response": result}


# ═══════════════════════════════════════════════════════════════════
#  TOOL 7 — Restart a container  (LOCAL: Docker socket | AZURE: az vm run-command)
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def restart_container(
    container: str,
    wait_seconds: int = 10,
    dry_run: bool = True,
) -> dict:
    """
    Restart a named EdgeFabric Docker container.

    Behaviour differs by DEPLOY_MODE (set via env var or --deploy-mode):

    ┌─ local  (docker-compose on single host) ───────────────────────────┐
    │  Uses the Docker Unix socket mounted into mcp-act.                  │
    │  All containers live on the same host — socket reaches them all.    │
    └─────────────────────────────────────────────────────────────────────┘
    ┌─ azure  (VMs — each service on its own VM) ─────────────────────────┐
    │  Uses `az vm run-command invoke` for SSH-less remote execution.      │
    │  Each container lives on a DIFFERENT VM.                            │
    │  Local Docker socket only sees mcp-act's own VM — useless for       │
    │  restarting services on other VMs.                                  │
    │                                                                      │
    │  Container → VM mapping (override via CONTAINER_TO_VM env var):     │
    │    load-balancer     → LoadBalancerVM1                               │
    │    service-registry  → ServiceRegistryVM                             │
    │    mosquitto         → ServiceRegistryVM                             │
    │    cache-node-1/2/3  → CacheNodeVM1/2/3                             │
    │    rebalance-service → RebalanceVM                                   │
    └─────────────────────────────────────────────────────────────────────┘

    Risk: 🟠 Medium — brief (~5–30s) outage for that container only.
    Cache node: quorum still met with 2 remaining nodes.

    Args:
        container:    Role name (load-balancer, service-registry, cache-node-1/2/3,
                      rebalance, mosquitto) or the exact Docker container name.
        wait_seconds: Seconds for graceful shutdown before SIGKILL (default 10).
        dry_run:      True → ActionProposal only. False → execute.
    """
    container_name = CONTAINER_NAMES.get(container, container)

    if DEPLOY_MODE == "azure":
        # ── Azure mode — find which VM hosts this container ──────────────
        target_vm = CONTAINER_TO_VM.get(container_name) or CONTAINER_TO_VM.get(container)
        if not target_vm:
            return {
                "error": (
                    f"No Azure VM mapping found for container '{container_name}'. "
                    f"Add it to the CONTAINER_TO_VM env var (JSON). "
                    f"Current mapping: {CONTAINER_TO_VM}"
                )
            }

        az_script = f"docker restart --time {wait_seconds} {container_name}"
        api_call  = (
            f"az vm run-command invoke -g {AZURE_RESOURCE_GROUP} -n {target_vm} "
            f"--command-id RunShellScript --scripts '{az_script}'"
        )

        if dry_run:
            return _proposal(
                action=f"Restart Container on Azure: {container_name}",
                target=f"Azure VM '{target_vm}' (resource group: {AZURE_RESOURCE_GROUP})",
                what=(
                    f"Execute via Azure control-plane: `{az_script}` on '{target_vm}'. "
                    "Azure run-command SSHes into the VM without needing an SSH key. "
                    "Docker sends SIGTERM → waits → SIGKILL if needed."
                    + (" Cache node re-registers with SR and rejoins SWIM on startup."
                       if "cache-node" in container else "")
                ),
                expected_outcome=(
                    f"Container '{container_name}' on '{target_vm}' running again in ~30s. "
                    + ("Node rejoins SWIM, SR re-registers, LB adds back to hash ring via MQTT."
                       if "cache-node" in container else
                       "Service healthy at /actuator/health.")
                ),
                risk_level="🟠 Medium",
                rollback=(
                    f"To view logs: az vm run-command invoke -g {AZURE_RESOURCE_GROUP} "
                    f"-n {target_vm} --scripts 'docker logs {container_name} --tail 100'"
                ),
                api_call=api_call,
                request_body=None,
            )

        def _az_restart():
            return _az(
                "vm", "run-command", "invoke",
                "-g", AZURE_RESOURCE_GROUP, "-n", target_vm,
                "--command-id", "RunShellScript",
                "--scripts", az_script,
            )

        loop   = asyncio.get_running_loop()
        result = await loop.run_in_executor(None, _az_restart)
        output = result.get("value", [{}])[0].get("message", str(result))
        return {
            "status": "executed", "mode": "azure",
            "action": "restart_container",
            "container": container, "container_name": container_name,
            "target_vm": target_vm, "az_output": output,
        }

    else:
        # ── Local mode — Docker CLI (cross-platform: Windows + Linux) ────
        if dry_run:
            return _proposal(
                action=f"Restart Container (local): {container_name}",
                target=f"Docker CLI (docker restart / docker compose restart)",
                what=(
                    f"`docker restart --time {wait_seconds} {container_name}`. "
                    f"Docker sends SIGTERM, waits {wait_seconds}s, then SIGKILL. "
                    "Container restarts with the same image and env vars."
                    + (" Cache node re-registers with SR on startup."
                       if "cache-node" in container else "")
                ),
                expected_outcome=(
                    f"Container '{container_name}' running again in ~30s. "
                    + ("Node rejoins SWIM, SR registers, LB adds back to ring."
                       if "cache-node" in container else
                       "Service healthy at /actuator/health.")
                ),
                risk_level="🟠 Medium",
                rollback=f"`docker logs {container_name} --tail 100` if it crash-loops.",
                api_call=f"docker restart --time {wait_seconds} {container_name}",
                request_body=None,
            )

        loop   = asyncio.get_running_loop()
        result = await loop.run_in_executor(
            None, _docker_restart, container_name, wait_seconds
        )
        success = result.get("status_code") in (200, 204)
        return {
            "status": "executed" if success else "error",
            "mode":   "local",
            "action": "restart_container",
            "container": container, "container_name": container_name,
            "docker_response": result,
        }


# ═══════════════════════════════════════════════════════════════════
#  TOOL 8a — Stop a container (does NOT restart it)
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def stop_container(
    container: str,
    wait_seconds: int = 10,
    dry_run: bool = True,
) -> dict:
    """
    Stop (but do NOT restart) a named EdgeFabric Docker container.

    Unlike restart_container this leaves the container in the Exited state.
    Use start_container to bring it back up, or docker-compose up to recreate it.

    Risk: 🟠 Medium — node is removed from SWIM + LB ring until manually started.
    Cache node: quorum still met with 2 remaining nodes. If a second node also
    goes down, quorum is lost and all cache operations will fail.

    Use this when you explicitly want to keep the node stopped (e.g., for
    maintenance, debugging, or controlled failover testing).

    Args:
        container:    Container role name or exact Docker name (cache-node-1/2/3,
                      load-balancer, service-registry, mosquitto).
        wait_seconds: Graceful shutdown timeout before SIGKILL (default 10).
        dry_run:      True → ActionProposal only. False → execute.
    """
    container_name = CONTAINER_NAMES.get(container, container)

    if DEPLOY_MODE == "azure":
        target_vm = CONTAINER_TO_VM.get(container_name) or CONTAINER_TO_VM.get(container)
        if not target_vm:
            return {"error": f"No Azure VM mapping found for container '{container_name}'."}
        az_script = f"docker stop --time {wait_seconds} {container_name}"
        api_call  = (
            f"az vm run-command invoke -g {AZURE_RESOURCE_GROUP} -n {target_vm} "
            f"--command-id RunShellScript --scripts '{az_script}'"
        )
        if dry_run:
            return _proposal(
                action=f"Stop Container on Azure: {container_name}",
                target=f"Azure VM '{target_vm}' (resource group: {AZURE_RESOURCE_GROUP})",
                what=(
                    f"Execute via Azure control-plane: `{az_script}` on '{target_vm}'. "
                    "Container is stopped (Exited state). It will NOT auto-restart."
                    + (" Cache node will deregister from SR and be removed from LB ring."
                       if "cache-node" in container else "")
                ),
                expected_outcome=(
                    f"Container '{container_name}' stopped. "
                    + ("Node DEAD in SWIM in ~30s. Use start_container to bring it back."
                       if "cache-node" in container else "Service offline at /actuator/health.")
                ),
                risk_level="🟠 Medium",
                rollback=f"Run start_container(container='{container}') to bring it back up.",
                api_call=api_call,
                request_body=None,
            )
        loop   = asyncio.get_running_loop()
        result = await loop.run_in_executor(None, lambda: _az(
            "vm", "run-command", "invoke",
            "-g", AZURE_RESOURCE_GROUP, "-n", target_vm,
            "--command-id", "RunShellScript",
            "--scripts", az_script,
        ))
        output = result.get("value", [{}])[0].get("message", str(result))
        return {"status": "executed", "mode": "azure", "action": "stop_container",
                "container": container, "container_name": container_name,
                "target_vm": target_vm, "az_output": output}

    else:
        # ── Local mode — Docker socket ─────────────────────────────────────────
        if dry_run:
            return _proposal(
                action=f"Stop Container (local): {container_name}",
                target="Docker socket",
                what=(
                    f"`docker stop --time {wait_seconds} {container_name}`. "
                    f"Docker sends SIGTERM, waits {wait_seconds}s, then SIGKILL. "
                    "Container moves to Exited state and does NOT auto-restart."
                    + (" Cache node deregisters from SR → LB removes from ring."
                       if "cache-node" in container else "")
                ),
                expected_outcome=(
                    f"Container '{container_name}' stopped (Exited). "
                    + ("SWIM detects node as DEAD in ~30s. Use start_container to recover."
                       if "cache-node" in container else "Service offline.")
                ),
                risk_level="🟠 Medium",
                rollback=f"Run start_container(container='{container}') to bring it back up.",
                api_call=f"docker stop --time {wait_seconds} {container_name}",
                request_body=None,
            )
        loop   = asyncio.get_running_loop()
        result = await loop.run_in_executor(None, _docker_stop, container_name, wait_seconds)
        success = result.get("status_code") in (204, 304)
        return {
            "status": "executed" if success else "error",
            "mode":   "local", "action": "stop_container",
            "container": container, "container_name": container_name,
            "docker_response": result,
        }


# ═══════════════════════════════════════════════════════════════════
#  TOOL 8b — Start a previously stopped container
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def start_container(
    container: str,
    dry_run: bool = True,
) -> dict:
    """
    Start a stopped (Exited) EdgeFabric Docker container.

    This is the counterpart to stop_container. Use after a deliberate stop to
    bring the container back online without recreating it.

    Risk: 🟢 Low — restores a previously stopped node. No data loss.
    Cache node: rejoins SWIM, re-registers with SR, LB adds back to hash ring.

    Args:
        container: Container role name or exact Docker name.
        dry_run:   True → ActionProposal only. False → execute.
    """
    container_name = CONTAINER_NAMES.get(container, container)

    if DEPLOY_MODE == "azure":
        target_vm = CONTAINER_TO_VM.get(container_name) or CONTAINER_TO_VM.get(container)
        if not target_vm:
            return {"error": f"No Azure VM mapping found for container '{container_name}'."}
        az_script = f"docker start {container_name}"
        api_call  = (
            f"az vm run-command invoke -g {AZURE_RESOURCE_GROUP} -n {target_vm} "
            f"--command-id RunShellScript --scripts '{az_script}'"
        )
        if dry_run:
            return _proposal(
                action=f"Start Container on Azure: {container_name}",
                target=f"Azure VM '{target_vm}'",
                what=f"Execute `{az_script}` on '{target_vm}' via Azure run-command.",
                expected_outcome=(
                    f"Container '{container_name}' running in ~30s. "
                    + ("Node rejoins SWIM and SR, LB ring updated via MQTT."
                       if "cache-node" in container else "Service healthy.")
                ),
                risk_level="🟢 Low",
                rollback="No rollback needed — use stop_container to stop it again.",
                api_call=api_call,
                request_body=None,
            )
        loop   = asyncio.get_running_loop()
        result = await loop.run_in_executor(None, lambda: _az(
            "vm", "run-command", "invoke",
            "-g", AZURE_RESOURCE_GROUP, "-n", target_vm,
            "--command-id", "RunShellScript",
            "--scripts", az_script,
        ))
        output = result.get("value", [{}])[0].get("message", str(result))
        return {"status": "executed", "mode": "azure", "action": "start_container",
                "container": container, "container_name": container_name,
                "target_vm": target_vm, "az_output": output}

    else:
        if dry_run:
            return _proposal(
                action=f"Start Container (local): {container_name}",
                target="Docker socket",
                what=(
                    f"`docker start {container_name}`. "
                    "Starts the existing container (same image and env vars)."
                    + (" Cache node will re-register with SR and rejoin SWIM on startup."
                       if "cache-node" in container else "")
                ),
                expected_outcome=(
                    f"Container '{container_name}' running in ~30s. "
                    + ("Node joins SWIM, SR registered, LB adds to ring via MQTT."
                       if "cache-node" in container else "Service healthy at /actuator/health.")
                ),
                risk_level="🟢 Low",
                rollback="Use stop_container to stop again if needed.",
                api_call=f"docker start {container_name}",
                request_body=None,
            )
        loop   = asyncio.get_running_loop()
        result = await loop.run_in_executor(None, _docker_start, container_name)
        success = result.get("status_code") in (204, 304)
        return {
            "status": "executed" if success else "error",
            "mode":   "local", "action": "start_container",
            "container": container, "container_name": container_name,
            "docker_response": result,
        }


# ═══════════════════════════════════════════════════════════════════
#  TOOL 9 — Update Load Balancer configuration at runtime
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def update_lb_config(
    property_name: str,
    value: str,
    dry_run: bool = True,
) -> dict:
    """
    Update a Load Balancer application property at runtime via Spring Actuator /env.
    Changes take effect immediately without restart for supported properties.

    Supported runtime-changeable properties:
      cache.repair.dedup-window-ms     — read-repair deduplication window (ms)
      cache.repair.retry-delay-ms      — read-repair retry delay (ms)
      cache.repair.max-retry-attempts  — read-repair max retries
      consistent.hash.virtual-nodes    — virtual nodes per physical node (restart recommended)
      consistent.hash.replication-factor — replication factor (restart recommended)
      health.check.interval            — health check poll interval (ms)
      health.check.timeout             — health check timeout (ms)
      health.check.max-failures        — failures before marking node down
      http.pool.max-total              — Apache HttpClient max total connections
      http.pool.max-per-route          — Apache HttpClient max connections per route
      http.timeout.connect-ms          — HTTP connect timeout (ms)
      http.timeout.socket-ms           — HTTP socket timeout (ms)
      logging.level.root               — root log level (DEBUG/INFO/WARN/ERROR)

    Risk: 🟡 Low — most are tuning parameters. Replication factor / virtual nodes
                    changes require restart to take effect on the ring.
    Note: Requires management.endpoints.web.exposure.include=env on the LB.

    Args:
        property_name: The Spring property key (dot-notation).
        value:         The new value as a string.
        dry_run:       True → return ActionProposal only. False → execute.
    """
    url  = f"{LB_URL}/actuator/env"
    body = {"name": property_name, "value": value}

    if dry_run:
        return _proposal(
            action=f"Update LB Config: {property_name} = {value}",
            target=f"Load Balancer ({LB_URL})",
            what=(
                f"POST {url} with body {body}. "
                "Spring Boot Actuator will set this property in the 'Manager' "
                "property source. @Value fields annotated with @RefreshScope will "
                "pick it up immediately; others require restart."
            ),
            expected_outcome=(
                f"GET {url}/{property_name} returns value='{value}'. "
                "Behavior changes on next use of the affected code path."
            ),
            risk_level="🟡 Low",
            rollback=(
                f"Call update_lb_config(property_name='{property_name}', value='<original>') "
                "to restore. Original values are in application.properties."
            ),
            api_call=f"POST {url}",
            request_body=body,
        )

    result = await _http("POST", url, json_body=body)
    return {"status": "executed", "action": "update_lb_config",
            "property": property_name, "value": value, "response": result}


# ═══════════════════════════════════════════════════════════════════
#  TOOL 9 — Update cache node configuration at runtime
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def update_cache_node_config(
    node: str,
    property_name: str,
    value: str,
    dry_run: bool = True,
) -> dict:
    """
    Update a cache node application property at runtime via Spring Actuator /env.

    Supported runtime-changeable properties:
      lru.max.drain                   — max LRU drain per maintenance cycle
      lru.maintenance.period.ms       — LRU maintenance tick interval (ms)
      lru.eviction.ratio              — fraction of capacity at which LRU evicts (0.0–1.0)
      cache.eviction.policy           — eviction policy: LRU | LFU | FIFO
      cache.websocket.enabled         — enable/disable WebSocket live view (true/false)
      swim.probe-interval             — SWIM probe interval (ms)
      swim.probe-timeout              — SWIM probe timeout (ms)
      swim.suspicion-multiplier       — SWIM suspicion timer multiplier
      swim.dead-node-reclaim-time     — time before dead node can rejoin (ms)
      registry.heartbeat.interval-ms  — SR heartbeat interval (0 = disable)
      rebalance.cleanup-delay-seconds — delay before orphan key cleanup after migration
      logging.level.root              — root log level (DEBUG/INFO/WARN/ERROR)

    Risk: 🟡 Low for tuning params. 🟠 Medium for eviction policy (may trigger
             a burst of evictions if capacity is near limit).

    Args:
        node:          Node role: "node-1", "node-2", "node-3", or "all".
        property_name: Spring property key (dot-notation).
        value:         New value as string.
        dry_run:       True → return ActionProposal only. False → execute.
    """
    targets = (
        {n: url for n, url in CACHE_NODE_URLS.items()}
        if node == "all"
        else {node: CACHE_NODE_URLS[node]}
        if node in CACHE_NODE_URLS
        else None
    )
    if targets is None:
        return {"error": f"Unknown node '{node}'. Valid: all, {list(CACHE_NODE_URLS)}"}

    body = {"name": property_name, "value": value}

    if dry_run:
        target_desc = (
            f"All cache nodes ({', '.join(targets.keys())})" if node == "all"
            else f"Cache {node} ({CACHE_NODE_URLS[node]})"
        )
        return _proposal(
            action=f"Update Cache Node Config: {property_name} = {value}",
            target=target_desc,
            what=(
                f"POST /actuator/env to each target node with body {body}. "
                "Sets the property in Spring's Manager property source."
            ),
            expected_outcome=(
                f"Property '{property_name}' = '{value}' on {node}. "
                "Takes effect on next use of the affected code path."
            ),
            risk_level=("🟠 Medium" if "eviction" in property_name.lower()
                        else "🟡 Low"),
            rollback=(
                f"Call update_cache_node_config(node='{node}', "
                f"property_name='{property_name}', value='<original>') to restore."
            ),
            api_call=f"POST /actuator/env × {len(targets)} node(s)",
            request_body=body,
        )

    results = {}
    for n, base_url in targets.items():
        try:
            r = await _http("POST", f"{base_url}/actuator/env", json_body=body)
            results[n] = {"status": "ok", "response": r}
        except Exception as e:
            results[n] = {"status": "error", "error": str(e)}

    return {"status": "executed", "action": "update_cache_node_config",
            "property": property_name, "value": value, "nodes": results}


# ═══════════════════════════════════════════════════════════════════
#  TOOL 10 — Update cache eviction policy (convenience wrapper)
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def update_eviction_policy(
    node: str,
    policy: str,
    dry_run: bool = True,
) -> dict:
    """
    Change the cache eviction policy on one or all cache nodes.
    This is a convenience wrapper around update_cache_node_config.

    Risk: 🟠 Medium — switching policy may trigger a burst of evictions
                       if the store is near capacity.
    Use when: LRU is evicting frequently-needed hot keys (try LFU),
              or you need strict FIFO ordering for debugging.

    Args:
        node:    "node-1", "node-2", "node-3", or "all".
        policy:  "LRU" (default), "LFU", or "FIFO".
        dry_run: True → return ActionProposal only. False → execute.
    """
    policy = policy.upper()
    if policy not in {"LRU", "LFU", "FIFO"}:
        return {"error": f"Invalid policy '{policy}'. Valid: LRU, LFU, FIFO"}

    return await update_cache_node_config(
        node=node,
        property_name="cache.eviction.policy",
        value=policy,
        dry_run=dry_run,
    )


# ═══════════════════════════════════════════════════════════════════
#  TOOL 11 — Update default TTL (convenience wrapper)
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def update_default_ttl(
    node: str,
    ttl_ms: int,
    dry_run: bool = True,
) -> dict:
    """
    Update the default TTL (time-to-live) for cache entries on one or all nodes.
    This is a convenience wrapper around update_cache_node_config.

    Note: Per-entry TTL (set via X-Expires header) always takes precedence.
          This default only applies to entries with no explicit TTL.

    Risk: 🟡 Low — only affects new writes; existing entries keep their TTL.
    Use when: Entries are expiring too quickly (increase TTL) or stale data
              is accumulating (decrease TTL).

    Args:
        node:    "node-1", "node-2", "node-3", or "all".
        ttl_ms:  New default TTL in milliseconds (e.g. 300000 = 5 minutes).
        dry_run: True → return ActionProposal only. False → execute.
    """
    if ttl_ms <= 0:
        return {"error": "ttl_ms must be > 0"}

    return await update_cache_node_config(
        node=node,
        property_name="cache.default-ttl-ms",
        value=str(ttl_ms),
        dry_run=dry_run,
    )


# ═══════════════════════════════════════════════════════════════════
#  TOOL 12 — Update LRU eviction ratio (convenience wrapper)
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def update_lru_eviction_ratio(
    node: str,
    ratio: float,
    dry_run: bool = True,
) -> dict:
    """
    Update the LRU eviction ratio — the fraction of cache capacity at which
    the LRU algorithm starts evicting the least-recently-used entries.

    Risk: 🟡 Low — lowering ratio causes more aggressive eviction;
                    raising ratio allows more memory use before eviction fires.
    Use when: High eviction rate causing cache miss surge (increase ratio),
              or OOM risk (decrease ratio to evict earlier).

    Args:
        node:    "node-1", "node-2", "node-3", or "all".
        ratio:   Eviction ratio between 0.1 and 0.99 (default: 0.75).
        dry_run: True → return ActionProposal only. False → execute.
    """
    if not (0.1 <= ratio <= 0.99):
        return {"error": "ratio must be between 0.1 and 0.99"}

    return await update_cache_node_config(
        node=node,
        property_name="lru.eviction.ratio",
        value=str(ratio),
        dry_run=dry_run,
    )


# ═══════════════════════════════════════════════════════════════════
#  TOOL 13 — Azure VM Start  (gated — AZURE_VM_ACTIONS_ENABLED required)
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def start_azure_vm(
    vm: str,
    dry_run: bool = True,
) -> dict:
    """
    Start (power on) a deallocated Azure VM in the EdgeFabric resource group.
    ⚠️  REQUIRES: AZURE_VM_ACTIONS_ENABLED=true environment variable.

    Risk: 🔴 High — starting the wrong VM in wrong order can break quorum.
                     Always start in order: ServiceRegistryVM → LoadBalancerVM → CacheNodeVMs.
    Use when: A VM was deallocated to save cost and needs to come back online.

    VM roles: service-registry, load-balancer-1, load-balancer-2,
              cache-node-1, cache-node-2, cache-node-3, rebalance

    Args:
        vm:      Friendly role name (see above).
        dry_run: True → return ActionProposal only. False → execute.
    """
    if not AZURE_VM_ACTIONS_ENABLED:
        return {
            "error": "Azure VM actions are disabled.",
            "fix":   "Set AZURE_VM_ACTIONS_ENABLED=true and restart the mcp-act server.",
        }

    vm_name = AZURE_VM_NAMES.get(vm, vm)
    az_cmd  = f"az vm start -g {AZURE_RESOURCE_GROUP} -n {vm_name}"

    if dry_run:
        return _proposal(
            action=f"Start Azure VM: {vm_name}",
            target=f"Azure resource group '{AZURE_RESOURCE_GROUP}'",
            what=(
                f"Run: {az_cmd}. Azure will power on the VM and restore its "
                "network interfaces. Services on the VM will auto-start if "
                "their Docker containers have '--restart unless-stopped'."
            ),
            expected_outcome=(
                f"VM '{vm_name}' transitions to 'running' state within 1–2 minutes. "
                "Services (Docker containers) start automatically. "
                "Cache node: registers with SR, joins SWIM cluster."
            ),
            risk_level="🔴 High",
            rollback=(
                f"Call stop_azure_vm(vm='{vm}') to deallocate again. "
                "WARNING: If this is a cache node VM, stopping it reduces replication "
                "from 3 → 2 nodes. If two cache VMs are down, quorum is lost."
            ),
            api_call=az_cmd,
            request_body=None,
        )

    def _start():
        _az("vm", "start", "-g", AZURE_RESOURCE_GROUP, "-n", vm_name)
        return "started"

    try:
        loop   = asyncio.get_running_loop()
        status = await loop.run_in_executor(None, _start)
        return {"status": status, "vm": vm, "vm_name": vm_name,
                "resource_group": AZURE_RESOURCE_GROUP,
                "note": "VM is starting. Use get_azure_vm_status() to poll."}
    except Exception as e:
        return {"status": "error", "vm": vm, "vm_name": vm_name, "error": str(e)}


# ═══════════════════════════════════════════════════════════════════
#  TOOL 14 — Azure VM Stop  (gated — AZURE_VM_ACTIONS_ENABLED required)
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def stop_azure_vm(
    vm: str,
    dry_run: bool = True,
) -> dict:
    """
    Stop (deallocate) an Azure VM — stops billing for compute.
    ⚠️  REQUIRES: AZURE_VM_ACTIONS_ENABLED=true environment variable.

    Risk: 🔴 High — stopping a cache node VM reduces active nodes.
                     If two cache VMs are stopped simultaneously, quorum is lost
                     (W=R=2 of 3 required). ALL cache operations will fail.
    Use when: Intentional maintenance / cost saving. NEVER during production load
              without a replacement node coming online.

    VM roles: service-registry, load-balancer-1, load-balancer-2,
              cache-node-1, cache-node-2, cache-node-3, rebalance

    Args:
        vm:      Friendly role name (see above).
        dry_run: True → return ActionProposal only. False → execute.
    """
    if not AZURE_VM_ACTIONS_ENABLED:
        return {
            "error": "Azure VM actions are disabled.",
            "fix":   "Set AZURE_VM_ACTIONS_ENABLED=true and restart the mcp-act server.",
        }

    vm_name = AZURE_VM_NAMES.get(vm, vm)
    az_cmd  = f"az vm deallocate -g {AZURE_RESOURCE_GROUP} -n {vm_name}"

    warning = ""
    if "cache-node" in vm:
        warning = (
            "⚠️ WARNING: This will reduce the cache cluster to 2 active nodes. "
            "Quorum (2 of 3) is still met, but ANY further node failure will "
            "break quorum and halt ALL cache operations. Do NOT stop a second "
            "cache VM until this one is running again."
        )

    if dry_run:
        return _proposal(
            action=f"Stop Azure VM: {vm_name}",
            target=f"Azure resource group '{AZURE_RESOURCE_GROUP}'",
            what=(
                f"Run: {az_cmd}. Azure sends SIGTERM to all processes, then "
                "deallocates the VM. Compute billing stops. Disks and IPs are retained."
                + (f" {warning}" if warning else "")
            ),
            expected_outcome=(
                f"VM '{vm_name}' transitions to 'deallocated' state. "
                "Services on VM stop. "
                + ("SR publishes NODE_REMOVED; LB removes node from ring via MQTT."
                   if "cache-node" in vm else "")
            ),
            risk_level="🔴 High",
            rollback=f"Call start_azure_vm(vm='{vm}') to restart.",
            api_call=az_cmd,
            request_body=None,
        )

    def _stop():
        _az("vm", "deallocate", "-g", AZURE_RESOURCE_GROUP, "-n", vm_name)
        return "stopped"

    try:
        loop   = asyncio.get_running_loop()
        status = await loop.run_in_executor(None, _stop)
        return {"status": status, "vm": vm, "vm_name": vm_name,
                "resource_group": AZURE_RESOURCE_GROUP}
    except Exception as e:
        return {"status": "error", "vm": vm, "vm_name": vm_name, "error": str(e)}


# ─────────────────────────────────────────────
# Proposal expiry TTL registry (seconds)
# Used by the ops-agent to expire pending proposals automatically.
# ─────────────────────────────────────────────
PROPOSAL_EXPIRY_TTL: dict[str, int] = {
    "flush_expired_ttl":       600,
    "set_log_level":          1800,
    "drain_node":              300,
    "warm_node":               600,
    "set_cache_capacity_limit": 900,
}


# ═══════════════════════════════════════════════════════════════════
#  TOOL 15 — Flush expired TTL entries on cache node(s)
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def flush_expired_ttl(
    node: str = "all",
    dry_run: bool = True,
) -> dict:
    """
    Trigger an immediate TTL sweep on one or all cache nodes to remove
    expired entries ahead of the next scheduled maintenance cycle.

    Risk: LOW — non-destructive sweep; no in-flight data loss.
    Use when: Cache memory is high and a large cohort of entries has
              recently expired but not yet been reaped.

    Args:
        node:    "node-1", "node-2", "node-3", or "all" (default).
        dry_run: True → return ActionProposal only (default). False → execute.
    """
    if dry_run:
        return _proposal(
            action="flush_expired_ttl",
            target=node,
            what="Trigger TTL sweep on all cache entries",
            expected_outcome="Expired entries removed; hit rate may briefly dip",
            risk_level="LOW",
            rollback="TTL sweep is non-reversible but safe; no data loss",
            api_call="POST /cache/ttl/flush",
            request_body={"node": node},
        )

    targets = (
        {n: url for n, url in CACHE_NODE_URLS.items()}
        if node == "all"
        else {node: CACHE_NODE_URLS[node]}
        if node in CACHE_NODE_URLS
        else None
    )
    if targets is None:
        return {"error": f"Unknown node '{node}'. Valid: all, {list(CACHE_NODE_URLS)}"}

    results = {}
    for n, base_url in targets.items():
        try:
            r = await _http("POST", f"{base_url}/cache/ttl/flush",
                            json_body={"node": n})
            results[n] = {"status": "ok", "response": r}
        except Exception as e:
            results[n] = {"status": "error", "error": str(e)}

    return {"status": "executed", "action": "flush_expired_ttl",
            "node": node, "nodes": results}


# ═══════════════════════════════════════════════════════════════════
#  TOOL 16 — Set logger level on a service at runtime
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def set_log_level(
    service: str,
    logger: str = "ROOT",
    level: str = "INFO",
    dry_run: bool = True,
) -> dict:
    """
    Change the log level of a named logger on a service via Spring Actuator
    /actuator/loggers/{logger} without a restart.

    Risk: LOW — no data impact; only affects log verbosity.
    Use when: Diagnosing an issue (set DEBUG), or reducing log noise under
              high load (set WARN/ERROR).

    Args:
        service: Target service role: "load-balancer", "service-registry",
                 "cache-node-1", "cache-node-2", "cache-node-3", or a base URL.
        logger:  Logger name (default "ROOT"). Examples: "ROOT", "com.epam".
        level:   Log level: "TRACE", "DEBUG", "INFO", "WARN", "ERROR", "OFF".
        dry_run: True → return ActionProposal only (default). False → execute.
    """
    if dry_run:
        return _proposal(
            action="set_log_level",
            target=service,
            what=f"Set {logger} logger to {level}",
            expected_outcome=(
                f"Logger '{logger}' on {service} emits at {level} level. "
                "Takes effect immediately on next log statement."
            ),
            risk_level="LOW",
            rollback=f"Call set_log_level(service='{service}', logger='{logger}', level='INFO') to restore.",
            api_call=f"POST /actuator/loggers/{logger}",
            request_body={"configuredLevel": level},
        )

    # Resolve base URL for the service
    _service_url_map = {
        "load-balancer":    LB_URL,
        "service-registry": SR_URL,
        **{n: u for n, u in CACHE_NODE_URLS.items()},
    }
    base_url = _service_url_map.get(service, service)

    try:
        r = await _http("POST", f"{base_url}/actuator/loggers/{logger}",
                        json_body={"configuredLevel": level})
        return {"status": "executed", "action": "set_log_level",
                "service": service, "logger": logger, "level": level, "response": r}
    except Exception as e:
        return {"status": "error", "action": "set_log_level",
                "service": service, "error": str(e)}


# ═══════════════════════════════════════════════════════════════════
#  TOOL 17 — Drain a cache node from the LB active ring
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def drain_node(
    node: str,
    drain_timeout_sec: int = 30,
    dry_run: bool = True,
) -> dict:
    """
    Remove a cache node from the Load Balancer active ring while keeping it
    registered in the Service Registry. In-flight requests are allowed to
    drain before the node is excluded from new routing decisions.

    Risk: MEDIUM — reduces the active ring to 2 nodes. Any additional node
                   failure during the drain window will break quorum.
    Use when: Performing maintenance on a node without triggering SR
              deregistration or a full SWIM departure.

    Args:
        node:              The node to drain (e.g. "node-2").
        drain_timeout_sec: Seconds to wait for in-flight requests to complete
                           before hard-excluding the node (default 30).
        dry_run:           True → return ActionProposal only (default).
                           False → execute (includes swim suspicion pre-check).
    """
    if dry_run:
        return _proposal(
            action="drain_node",
            target=node,
            what=(
                f"Remove {node} from LB active ring while keeping SR registration"
            ),
            expected_outcome=(
                f"In-flight requests drain within {drain_timeout_sec}s. "
                f"Active ring reduces to 2 nodes. "
                "Any additional node failure during drain window will break quorum."
            ),
            risk_level="MEDIUM",
            rollback="Re-add node to LB active ring via update_lb_config",
            api_call="POST /lb/ring/drain",
            request_body={"node": node, "timeout_sec": drain_timeout_sec},
        )

    # Pre-check: verify no swim suspicion on non-target nodes before draining.
    # Draining under suspicion increases the risk of quorum loss.
    try:
        swim_results = {}
        for n, base_url in CACHE_NODE_URLS.items():
            if n == node:
                continue
            try:
                health = await _http("GET", f"{base_url}/swim/health")
                swim_results[n] = health
            except Exception as e:
                swim_results[n] = {"status": "UNREACHABLE", "error": str(e)}

        suspicious_nodes = [
            n for n, h in swim_results.items()
            if h.get("suspicionCount", h.get("suspicion_count", 0)) > 0
        ]
        if suspicious_nodes:
            return {
                "status": "error",
                "reason": "pre-check blocked: suspicion detected on cluster",
                "suspicious_nodes": suspicious_nodes,
            }
    except Exception as e:
        return {"status": "error", "reason": f"swim pre-check failed: {e}"}

    try:
        result = await _http(
            "POST", f"{LB_URL}/lb/ring/drain",
            json_body={"node": node, "timeout_sec": drain_timeout_sec},
        )
        return {"status": "executed", "action": "drain_node",
                "node": node, "drain_timeout_sec": drain_timeout_sec,
                "response": result}
    except Exception as e:
        return {"status": "error", "action": "drain_node",
                "node": node, "error": str(e)}


# ═══════════════════════════════════════════════════════════════════
#  TOOL 18 — Warm a cache node with hot-key sample
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def warm_node(
    node: str,
    sample_pct: float = 10.0,
    dry_run: bool = True,
) -> dict:
    """
    Seed a cache node with the top N% of hot keys from peer nodes to
    pre-warm it before re-admitting it to the active ring.

    IMPORTANT: This tool checks SWIM cluster health BEFORE proceeding.
    If any node is not ALIVE, the operation is blocked to prevent
    cache inconsistency on a degraded cluster.

    Risk: MEDIUM — increases inter-node read traffic during seeding.
    Use when: A node has rejoined after maintenance and needs its cache
              populated before taking live traffic.

    Args:
        node:       The target node to warm (e.g. "node-1").
        sample_pct: Percentage of hot keys to seed (default 10.0).
        dry_run:    True → return ActionProposal only (default).
                    False → execute (swim guard always runs).
    """
    # Swim pre-check guard — applies in BOTH dry_run=True and dry_run=False paths.
    # All nodes must be ALIVE before warming to avoid seeding stale data into a
    # degraded cluster where replication may be incomplete.
    degraded_nodes = []
    try:
        for n, base_url in CACHE_NODE_URLS.items():
            try:
                health = await _http("GET", f"{base_url}/swim/health")
                node_status = health.get("status", "")
                if str(node_status).upper() != "ALIVE":
                    degraded_nodes.append(n)
            except Exception:
                degraded_nodes.append(n)
    except Exception as e:
        return {
            "status": "error",
            "reason": (
                "warm_node blocked: cluster degraded — not all nodes ALIVE "
                f"(get_swim_health check failed: {e})"
            ),
            "degraded_nodes": [],
        }

    if degraded_nodes:
        return {
            "status": "error",
            "reason": "warm_node blocked: cluster degraded — not all nodes ALIVE",
            "degraded_nodes": degraded_nodes,
        }

    if dry_run:
        return _proposal(
            action="warm_node",
            target=node,
            what=(
                f"Seed {node} with the top {sample_pct}% of hot keys "
                "from peer cache nodes"
            ),
            expected_outcome=f"Top {sample_pct}% of hot keys seeded to {node}",
            risk_level="MEDIUM",
            rollback="Evict seeded keys via flush",
            api_call="POST /cache/warm",
            request_body={"sample_pct": sample_pct},
        )

    if node not in CACHE_NODE_URLS:
        return {"error": f"Unknown node: {node}. Valid: {list(CACHE_NODE_URLS)}"}

    base_url = CACHE_NODE_URLS[node]
    try:
        result = await _http("POST", f"{base_url}/cache/warm",
                             json_body={"sample_pct": sample_pct})
        return {"status": "executed", "action": "warm_node",
                "node": node, "sample_pct": sample_pct, "response": result}
    except Exception as e:
        return {"status": "error", "action": "warm_node",
                "node": node, "error": str(e)}


# ═══════════════════════════════════════════════════════════════════
#  TOOL 19 — Set cache capacity limit (max entries) on a node
# ═══════════════════════════════════════════════════════════════════
@mcp.tool()
async def set_cache_capacity_limit(
    node: str,
    max_entries: int,
    dry_run: bool = True,
) -> dict:
    """
    Update the maximum number of entries a cache node will hold before
    eviction begins, via Spring Actuator /actuator/env.

    Risk: MEDIUM — reducing max_entries below current fill level will trigger
                   immediate evictions. Increasing it consumes more heap.
    Use when: Tuning cache capacity after node resize, or reducing capacity
              to force earlier eviction ahead of a traffic spike.

    Args:
        node:        "node-1", "node-2", "node-3", or "all".
        max_entries: New maximum entry count (must be > 0).
        dry_run:     True → return ActionProposal only (default). False → execute.
    """
    if max_entries <= 0:
        return {"error": "max_entries must be > 0"}

    if dry_run:
        return _proposal(
            action="set_cache_capacity_limit",
            target=node,
            what=f"Set max entries to {max_entries}",
            expected_outcome=(
                f"cache.max-entries = {max_entries} on {node}. "
                "Eviction fires immediately if current entries exceed new limit."
            ),
            risk_level="MEDIUM",
            rollback=(
                f"Call set_cache_capacity_limit(node='{node}', max_entries=<original>) "
                "to restore. Original value is in application.properties."
            ),
            api_call="POST /actuator/env",
            request_body={"name": "cache.max-entries", "value": str(max_entries)},
        )

    targets = (
        {n: url for n, url in CACHE_NODE_URLS.items()}
        if node == "all"
        else {node: CACHE_NODE_URLS[node]}
        if node in CACHE_NODE_URLS
        else None
    )
    if targets is None:
        return {"error": f"Unknown node '{node}'. Valid: all, {list(CACHE_NODE_URLS)}"}

    body = {"name": "cache.max-entries", "value": str(max_entries)}
    results = {}
    for n, base_url in targets.items():
        try:
            r = await _http("POST", f"{base_url}/actuator/env", json_body=body)
            results[n] = {"status": "ok", "response": r}
        except Exception as e:
            results[n] = {"status": "error", "error": str(e)}

    return {"status": "executed", "action": "set_cache_capacity_limit",
            "node": node, "max_entries": max_entries, "nodes": results}


# ═══════════════════════════════════════════════════════════════════
#  Entrypoint
# ═══════════════════════════════════════════════════════════════════
if __name__ == "__main__":
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)s [%(name)s] %(message)s",
        datefmt="%Y-%m-%dT%H:%M:%S",
    )

    host = _args.host
    port = _args.port

    az_status = "✅ ENABLED" if AZURE_VM_ACTIONS_ENABLED else "🔒 DISABLED (set AZURE_VM_ACTIONS_ENABLED=true)"

    print(f"""
╔══════════════════════════════════════════════════════════╗
║         MCP Act Server — Phase 3 (Gated Actions)         ║
╠══════════════════════════════════════════════════════════╣
║  SR            : {SR_URL:<42}║
║  LB            : {LB_URL:<42}║
║  Rebalance     : {REBALANCE_URL:<42}║
║  Cache nodes   : {', '.join(CACHE_NODE_URLS.values()):<42}║
║  Docker socket : {DOCKER_SOCKET:<42}║
║  Azure RG      : {AZURE_RESOURCE_GROUP:<42}║
║  Azure VM actions: {az_status:<40}║
╠══════════════════════════════════════════════════════════╣
║  Listening     : http://{host}:{port:<36}║
╠══════════════════════════════════════════════════════════╣
║  ACCESS:                                                  ║
║   Local  → http://localhost:{port}  (Ops Agent on host)    ║
║   Docker → http://mcp-act:{port}    (same compose network) ║
║   Azure  → http://<vm-private-ip>:{port} (VNet only)       ║
║   Security: Azure NSG restricts 8300 to VNet CIDR         ║
╠══════════════════════════════════════════════════════════╣
║  SAFETY: All tools default dry_run=True.                  ║
║  Set dry_run=False only after human approval.             ║
╚══════════════════════════════════════════════════════════╝

Tools registered (21):
  1.  deregister_dead_node           🟡 Low
  2.  force_swim_rejoin              🟡 Low
  3.  toggle_tracing                 🟢 Minimal
  4.  trigger_rebalance              🟠 Medium
  5.  control_rebalance              🟡 Low
  6.  adjust_rebalance_throttle      🟡 Low
  7.  restart_container              🟠 Medium
  8.  stop_container                 🟠 Medium
  9.  start_container                🟢 Low
  10. update_lb_config               🟡 Low
  11. update_cache_node_config       🟡 Low
  12. update_eviction_policy         🟠 Medium
  13. update_default_ttl             🟡 Low
  14. update_lru_eviction_ratio      🟡 Low
  15. start_azure_vm                 🔴 High  [{az_status.split()[0]}]
  16. stop_azure_vm                  🔴 High  [{az_status.split()[0]}]
  17. flush_expired_ttl              🟡 Low
  18. set_log_level                  🟡 Low
  19. drain_node                     🟠 Medium
  20. warm_node                      🟠 Medium
  21. set_cache_capacity_limit       🟠 Medium

Override URLs: CLI args (--sr-url ...) or env vars (SR_URL=...)
""")

    mcp.run(transport="sse", host=host, port=port)

