import argparse, asyncio, json
from fastmcp import Client
from fastmcp.client.transports import SSETransport

parser = argparse.ArgumentParser()
parser.add_argument("--base-url", default="http://localhost:8200")
BASE = parser.parse_args().base_url

PASS = 0
FAIL = 0

def parse_result(r):
    try:
        if hasattr(r, "content") and r.content:
            text = r.content[0].text if hasattr(r.content[0], "text") else str(r.content[0])
            return json.loads(text)
        return json.loads(str(r))
    except Exception:
        return {"raw": str(r)}

def assert_keys(d, keys, label):
    global PASS, FAIL
    missing = [k for k in keys if k not in d]
    if missing:
        print(f"  FAIL   {label:<45} missing keys: {missing}")
        FAIL += 1
        return False
    print(f"  PASS   {label}")
    PASS += 1
    return True

def assert_in(value, allowed, label):
    global PASS, FAIL
    if value not in allowed:
        print(f"  FAIL   {label:<45} got '{value}', expected one of {allowed}")
        FAIL += 1
        return False
    print(f"  PASS   {label}")
    PASS += 1
    return True

def assert_equal(actual, expected, label):
    global PASS, FAIL
    if actual != expected:
        print(f"  FAIL   {label:<45} got {actual}, expected {expected}")
        FAIL += 1
        return False
    print(f"  PASS   {label}")
    PASS += 1
    return True

async def main():
    global PASS, FAIL
    print(f"\n=== MCP Observe Test  server={BASE} ===\n")
    transport = SSETransport(f"{BASE}/sse")
    async with Client(transport) as client:

        # ── Phase 1 — List tools ────────────────────────────────────────────
        print("PHASE 1: List tools")
        tools = await client.list_tools()
        tool_names = {t.name for t in tools}
        print(f"  Found {len(tools)} tools:")
        for t in tools:
            print(f"    - {t.name}")

        # AC-meta: total tool count must be 28 (21 existing + 7 new)
        print("\nPHASE 1 assertion: tool count == 28")
        assert_equal(len(tools), 28, "len(tools) == 28")

        # ── Phase 2 — Structural assertions for the 7 new tools ────────────
        print("\nPHASE 2: New tool structural assertions (TDD — all should FAIL until implemented)\n")

        # ── AC-1: get_cache_capacity ────────────────────────────────────────
        # Expected response structure:
        #   {status: ok, nodes: {nodeName: {fill_pct, ...}}, pressure_nodes: [...]}
        print("[AC-1] get_cache_capacity")
        try:
            r = await client.call_tool("get_cache_capacity", {"node": "all"})
            d = parse_result(r)
            ok = assert_keys(d, ["nodes", "pressure_nodes"], "get_cache_capacity: top-level keys")
            if ok and isinstance(d["nodes"], dict):
                for node_name, node_data in d["nodes"].items():
                    assert_keys(node_data, ["fill_pct"], f"get_cache_capacity: nodes[{node_name}].fill_pct")
                    break  # check only first node if multi-node
            elif ok:
                print(f"  FAIL   get_cache_capacity: 'nodes' should be a dict, got {type(d['nodes'])}")
                FAIL += 1
        except Exception as e:
            print(f"  FAIL   get_cache_capacity raised: {e}")
            FAIL += 1

        # ── AC-2: get_eviction_metrics ──────────────────────────────────────
        # Expected response structure:
        #   {status: ok, nodes: {nodeName: {evictions_per_sec, ...}}}
        print("\n[AC-2] get_eviction_metrics")
        try:
            r = await client.call_tool("get_eviction_metrics", {"node": "all"})
            d = parse_result(r)
            ok = assert_keys(d, ["nodes"], "get_eviction_metrics: top-level 'nodes' key")
            if ok and isinstance(d["nodes"], dict):
                for node_name, node_data in d["nodes"].items():
                    assert_keys(node_data, ["evictions_per_sec"], f"get_eviction_metrics: nodes[{node_name}].evictions_per_sec")
                    break
            elif ok:
                print(f"  FAIL   get_eviction_metrics: 'nodes' should be a dict, got {type(d['nodes'])}")
                FAIL += 1
        except Exception as e:
            print(f"  FAIL   get_eviction_metrics raised: {e}")
            FAIL += 1

        # ── AC-3: get_ttl_expiry_stats ──────────────────────────────────────
        # Expected response structure:
        #   {status: ok, nodes: {nodeName: {expiry_rate, bucket_distribution, ...}}}
        print("\n[AC-3] get_ttl_expiry_stats")
        try:
            r = await client.call_tool("get_ttl_expiry_stats", {"node": "all"})
            d = parse_result(r)
            ok = assert_keys(d, ["nodes"], "get_ttl_expiry_stats: top-level 'nodes' key")
            if ok and isinstance(d["nodes"], dict):
                for node_name, node_data in d["nodes"].items():
                    assert_keys(node_data, ["expiry_rate", "bucket_distribution"], f"get_ttl_expiry_stats: nodes[{node_name}] keys")
                    break
            elif ok:
                print(f"  FAIL   get_ttl_expiry_stats: 'nodes' should be a dict, got {type(d['nodes'])}")
                FAIL += 1
        except Exception as e:
            print(f"  FAIL   get_ttl_expiry_stats raised: {e}")
            FAIL += 1

        # ── AC-4: get_cache_hit_rate_trend ──────────────────────────────────
        # Expected response structure:
        #   {status: ok, current_hit_rate, delta_5m, delta_1h, trend: 'improving'|'stable'|'degrading'}
        print("\n[AC-4] get_cache_hit_rate_trend")
        try:
            r = await client.call_tool("get_cache_hit_rate_trend", {})
            d = parse_result(r)
            ok = assert_keys(d, ["trend"], "get_cache_hit_rate_trend: 'trend' key present")
            if ok:
                assert_in(d["trend"], ["improving", "stable", "degrading"], "get_cache_hit_rate_trend: trend value")
        except Exception as e:
            print(f"  FAIL   get_cache_hit_rate_trend raised: {e}")
            FAIL += 1

        # ── AC-5: get_mqtt_health ───────────────────────────────────────────
        # Expected response structure:
        #   {status: ok, tcp_connected: bool, subscriber_active: bool, delivery_lag_ms: number}
        print("\n[AC-5] get_mqtt_health")
        try:
            r = await client.call_tool("get_mqtt_health", {})
            d = parse_result(r)
            assert_keys(d, ["tcp_connected", "subscriber_active", "delivery_lag_ms"], "get_mqtt_health: required keys")
        except Exception as e:
            print(f"  FAIL   get_mqtt_health raised: {e}")
            FAIL += 1

        # ── AC-6: get_node_memory_usage ─────────────────────────────────────
        # Expected response structure:
        #   {status: ok, nodes: {nodeName: {heap_used_mb, heap_max_mb, gc_pause_sum_sec, ...}}}
        print("\n[AC-6] get_node_memory_usage")
        try:
            r = await client.call_tool("get_node_memory_usage", {"node": "all"})
            d = parse_result(r)
            ok = assert_keys(d, ["nodes"], "get_node_memory_usage: top-level 'nodes' key")
            if ok and isinstance(d["nodes"], dict):
                for node_name, node_data in d["nodes"].items():
                    assert_keys(node_data, ["heap_used_mb", "heap_max_mb", "gc_pause_sum_sec"], f"get_node_memory_usage: nodes[{node_name}] keys")
                    break
            elif ok:
                print(f"  FAIL   get_node_memory_usage: 'nodes' should be a dict, got {type(d['nodes'])}")
                FAIL += 1
        except Exception as e:
            print(f"  FAIL   get_node_memory_usage raised: {e}")
            FAIL += 1

        # ── AC-7: get_wal_size ──────────────────────────────────────────────
        # Expected response structure:
        #   {status: ok, nodes: {nodeName: {size_mb, estimated_recovery_sec, ...}}}
        print("\n[AC-7] get_wal_size")
        try:
            r = await client.call_tool("get_wal_size", {"node": "all"})
            d = parse_result(r)
            ok = assert_keys(d, ["nodes"], "get_wal_size: top-level 'nodes' key")
            if ok and isinstance(d["nodes"], dict):
                for node_name, node_data in d["nodes"].items():
                    assert_keys(node_data, ["size_mb", "estimated_recovery_sec"], f"get_wal_size: nodes[{node_name}] keys")
                    break
            elif ok:
                print(f"  FAIL   get_wal_size: 'nodes' should be a dict, got {type(d['nodes'])}")
                FAIL += 1
        except Exception as e:
            print(f"  FAIL   get_wal_size raised: {e}")
            FAIL += 1

    # ── Summary ─────────────────────────────────────────────────────────────
    total = PASS + FAIL
    print(f"\n{'='*60}")
    print(f"  Results: {PASS}/{total} passed,  {FAIL}/{total} FAILED")
    if FAIL > 0:
        print("  STATUS: FAIL  (expected — tools not yet implemented)")
    else:
        print("  STATUS: PASS")
    print(f"{'='*60}\n")

asyncio.run(main())
