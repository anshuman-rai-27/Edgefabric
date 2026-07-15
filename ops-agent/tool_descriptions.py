"""LLM-optimised tool descriptions.

These short descriptions tell the LLM *when* to pick each tool, not what it
does in detail. Server docstrings (written for developers) are preserved in the
MCP protocol responses — only the agent's LLM calls use these overrides.
"""

TOOL_LLM_DESCRIPTIONS: dict[str, str] = {

    # ── OBSERVE: Overview & SLOs ─────────────────────────────────────────────
    "get_system_overview": (
        "PRIMARY TOOL. Call this FIRST for any health check or unknown anomaly. "
        "Returns everything in one call: all 5 SLO statuses, all service health, "
        "SWIM suspicion counts, LB ring vs SR node counts, drift flag, error counts, "
        "and rebalance status. Only call other tools if this shows a specific problem."
    ),
    "get_slo_status": (
        "Call when you need just the 5 SLO values (error_rate, p99_read_latency_ms, "
        "p99_write_latency_ms, quorum_success_rate, cache_hit_rate) vs targets. "
        "Prefer get_system_overview() unless you only need SLOs."
    ),

    # ── OBSERVE: Service & Node health ───────────────────────────────────────
    "get_service_health": (
        "Call to check if a Spring Boot service is UP or DOWN via /actuator/health. "
        "Use service='all' to check all 5 services at once, or name one specific service. "
        "Does NOT check SWIM — use get_swim_health() for cache node cluster state."
    ),
    "get_swim_health": (
        "Call when a cache node may be isolated or suspect. Returns SWIM member count, "
        "suspicion timer count, and incarnation number per node. "
        "High suspicion count (>0) means the cluster is actively failing over a node. "
        "Use node='all' to compare all nodes simultaneously."
    ),
    "get_swim_members": (
        "Call to see the full SWIM membership list from a node's perspective — "
        "each peer's state (ALIVE/SUSPECT/DEAD), incarnation, address, port. "
        "Use only when get_swim_health() shows a problem and you need the full member list."
    ),
    "get_lb_registered_nodes": (
        "Call to see which nodes are currently on the Load Balancer's consistent hash ring. "
        "Compare with get_sr_registered_nodes() to detect drift. "
        "Or call check_node_drift() which does both comparisons in one call."
    ),
    "get_sr_registered_nodes": (
        "Call to see which nodes are registered in the Service Registry's in-memory store. "
        "Compare with get_lb_registered_nodes() to detect drift. "
        "Or call check_node_drift() which does both in one call."
    ),
    "check_node_drift": (
        "Call to detect if LB ring and Service Registry are out of sync. "
        "Returns in_lb_only (ghost nodes), in_sr_only (nodes LB doesn't know about), in_both. "
        "Healthy state: all 3 nodes in both. Any drift means MQTT event was missed."
    ),

    # ── OBSERVE: Latency & Rebalance ─────────────────────────────────────────
    "get_node_call_latency": (
        "Call when read or write latency SLO is breached. Returns P50/P95/P99 latency "
        "and error rate PER cache node instance from Prometheus. "
        "Identifies which specific node is the slowest — essential for targeted restart decisions."
    ),
    "get_rebalance_status": (
        "Call to check if a rebalance is running (IDLE/IN_PROGRESS/PAUSED), its progress, "
        "and current throttle setting. Call before proposing trigger_rebalance to avoid "
        "starting a second rebalance while one is already running."
    ),

    # ── OBSERVE: Logs ────────────────────────────────────────────────────────
    "get_recent_logs": (
        "Call to fetch recent log lines from Loki. Use level='ERROR' to find error spikes. "
        "Use service='cache-node-2' to focus on one service. "
        "Default: last 10 min, all services. Call after get_system_overview() shows error counts."
    ),
    "get_error_count_by_service": (
        "Call to quickly rank services by ERROR log count in the last N minutes. "
        "Use this BEFORE get_recent_logs() to know which service to focus on. "
        "Returns ordered list: [{service, error_count}]."
    ),
    "get_swim_event_logs": (
        "Call when a node is SUSPECT or DEAD to see the SWIM state transition history. "
        "Shows ALIVE/SUSPECT/DEAD events, gossip, probe results. "
        "Use after get_swim_health() shows suspicion timers or dead nodes."
    ),
    "get_wal_recovery_logs": (
        "Call ONLY after a cache node has restarted to verify WAL data was recovered. "
        "WAL recovery is automatic — this is purely a confirmation check. "
        "Returns recovery_detected=true/false and the log lines."
    ),
    "get_logs_by_correlation_id": (
        "Call to trace ONE specific request end-to-end across all services using its "
        "X-Correlation-ID. Only use when an operator gives you a specific correlation ID "
        "to investigate. Not useful for general health checks."
    ),
    "query_prometheus": (
        "Call to run a custom PromQL query not covered by other tools. "
        "Use only when standard tools don't expose the metric you need. "
        "Requires valid PromQL syntax."
    ),

    # ── OBSERVE: Azure (Phase 5 only — requires AZURE_TOOLS_ENABLED=true) ───
    "get_azure_vm_status": (
        "AZURE PHASE 5 ONLY. Call to check power state of Azure VMs in resource group epm-icmp. "
        "Use vm='all' for all VMs. Required before proposing start_azure_vm or stop_azure_vm."
    ),
    "get_azure_vm_ips": (
        "AZURE PHASE 5 ONLY. Call to get public/private IPs of Azure VMs. "
        "Use when building service URLs for Azure deployment."
    ),
    "get_azure_cluster_health": (
        "AZURE PHASE 5 ONLY. Combined check: VM power states + Spring Actuator health for all roles. "
        "Use instead of get_service_health() when deployed on Azure VMs."
    ),

    # ── ACT: Node remediation ─────────────────────────────────────────────────
    "deregister_dead_node": (
        "🟡 LOW RISK. Removes a dead node from Service Registry so LB stops routing to it. "
        "ONLY use when SWIM has confirmed the node is DEAD (check get_swim_health() first). "
        "Triggers NODE_REMOVED MQTT event → LB shrinks hash ring. Always dry_run=True first."
    ),
    "force_swim_rejoin": (
        "🟡 LOW RISK. Forces an isolated node back into the SWIM cluster. "
        "Try THIS before restart_container — it's softer and reversible. "
        "Use when a node shows 0 SWIM members or stuck suspicion timers. Always dry_run=True first."
    ),
    "restart_container": (
        "🟠 MEDIUM RISK. Restarts a named Docker container (graceful SIGTERM then SIGKILL, then auto-starts). "
        "Cache node: restarts, re-registers with SR, rejoins SWIM — quorum met with 2 remaining. "
        "Use when node needs a REBOOT, not when operator explicitly wants to STOP it. "
        "ONLY propose after checking SWIM health + error logs. Always dry_run=True first. "
        "Try force_swim_rejoin first if node is just isolated."
    ),
    "stop_container": (
        "🟠 MEDIUM RISK. Stops a Docker container — leaves it in Exited state, does NOT auto-restart. "
        "Use when operator explicitly says 'stop' (not restart). "
        "Cache node: SWIM marks it DEAD in ~30s, LB removes from ring. Quorum met with 2 remaining. "
        "Always dry_run=True first. Use start_container to bring it back."
    ),
    "start_container": (
        "🟢 LOW RISK. Starts a previously stopped (Exited) Docker container. "
        "Use after stop_container to bring a node back online. "
        "Cache node: rejoins SWIM, re-registers with SR, LB adds back to ring. Always dry_run=True first."
    ),

    # ── ACT: Rebalance ───────────────────────────────────────────────────────
    "trigger_rebalance": (
        "🟠 MEDIUM RISK. Starts data rebalance across cache nodes via Load Balancer. "
        "Use after node topology changes (node added/removed) or sustained eviction pressure. "
        "Check get_rebalance_status() first — don't start if one is already running. dry_run=True first."
    ),
    "control_rebalance": (
        "🟡 LOW RISK. Pause, resume, or cancel an in-progress rebalance. "
        "Use pause when rebalance is causing latency spikes under high load. "
        "Use cancel when node topology changed again. Always dry_run=True first."
    ),
    "adjust_rebalance_throttle": (
        "🟡 LOW RISK. Changes the inter-batch delay (ms) of a running rebalance. "
        "Increase delay_ms to reduce impact on live traffic. "
        "Decrease delay_ms to finish faster (more inter-node HTTP traffic). dry_run=True first."
    ),

    # ── ACT: Configuration ───────────────────────────────────────────────────
    "toggle_tracing": (
        "🟢 MINIMAL RISK. Enables/disables X-Correlation-ID injection on Load Balancer. "
        "Enable when investigating a specific request flow (then use get_logs_by_correlation_id). "
        "Disable under extreme load where log I/O is a bottleneck. Reversible instantly. dry_run=True first."
    ),
    "update_lb_config": (
        "🟡 LOW RISK. Updates a Load Balancer Spring property at runtime via /actuator/env. "
        "Supported: read-repair settings, HTTP pool sizes, health check intervals, log level. "
        "Changes take effect immediately for @RefreshScope beans. dry_run=True first."
    ),
    "update_cache_node_config": (
        "🟡 LOW RISK (🟠 MEDIUM for eviction policy). Updates a cache node Spring property at runtime. "
        "Supported: LRU settings, SWIM probe timers, eviction policy, TTL, log level. "
        "Use node='all' to update all 3 nodes simultaneously. dry_run=True first."
    ),
    "update_eviction_policy": (
        "🟠 MEDIUM RISK. Switches cache eviction policy (LRU/LFU/FIFO) on one or all nodes. "
        "Use when LRU is evicting hot keys too aggressively (try LFU). "
        "May trigger a burst of evictions if store is near capacity. dry_run=True first."
    ),
    "update_default_ttl": (
        "🟡 LOW RISK. Changes the default TTL (ms) for new cache entries. "
        "Does NOT affect existing entries. Use when entries expire too fast (increase) "
        "or stale data accumulates (decrease). dry_run=True first."
    ),
    "update_lru_eviction_ratio": (
        "🟡 LOW RISK. Sets the capacity fraction at which LRU starts evicting (0.1–0.99). "
        "Increase if high eviction rate is causing miss surge. "
        "Decrease if OOM risk. Default is 0.75. dry_run=True first."
    ),

    # ── ACT: Azure VM (Phase 5 only — requires AZURE_VM_ACTIONS_ENABLED=true) ─
    "start_azure_vm": (
        "🔴 HIGH RISK. Starts a deallocated Azure VM. REQUIRES AZURE_VM_ACTIONS_ENABLED=true. "
        "Always start in order: ServiceRegistryVM → LoadBalancerVM → CacheNodeVMs. "
        "VM takes 1-2 min to boot + services auto-start. Always dry_run=True first."
    ),
    "stop_azure_vm": (
        "🔴 HIGH RISK. Deallocates an Azure VM (compute billing stops). REQUIRES AZURE_VM_ACTIONS_ENABLED=true. "
        "WARNING: stopping 2 cache node VMs simultaneously = quorum lost = ALL cache operations fail. "
        "NEVER stop during production load without a replacement coming online. dry_run=True first."
    ),
}
