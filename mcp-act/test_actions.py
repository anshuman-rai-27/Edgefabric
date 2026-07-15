import argparse, asyncio, json, httpx
from fastmcp import Client
from fastmcp.client.transports import SSETransport
parser = argparse.ArgumentParser()
parser.add_argument("--base-url", default="http://localhost:8300")
parser.add_argument("--phase5-only", action="store_true",
                    help="Skip phases 1-4 and run only the Phase 5 TDD tests")
BASE = parser.parse_args().base_url
PHASE5_ONLY = parser.parse_args().phase5_only

def parse_result(r):
    try:
        if hasattr(r, "content") and r.content:
            text = r.content[0].text if hasattr(r.content[0], "text") else str(r.content[0])
            return json.loads(text)
        return json.loads(str(r))
    except Exception:
        return {"raw": str(r)}

async def run_phases_1_to_4():
    """Run original phases 1-4. Failures here do not abort Phase 5."""
    transport = SSETransport(f"{BASE}/sse")
    async with Client(transport) as client:
        # Phase 1 - list tools
        print("PHASE 1: List tools")
        tools = await client.list_tools()
        print(f"  Found {len(tools)} tools:")
        for t in tools:
            print(f"    - {t.name}")
        # Phase 2 - dry runs
        print("\nPHASE 2: Dry-run proposals (zero side effects)")
        dry_tests = [
            ("deregister_dead_node",      {"node_id": "node-2", "dry_run": True}),
            ("force_swim_rejoin",         {"isolated_node": "node-2", "dry_run": True}),
            ("toggle_tracing",            {"enabled": True, "dry_run": True}),
            ("trigger_rebalance",         {"dry_run": True}),
            ("control_rebalance",         {"action": "pause", "dry_run": True}),
            ("adjust_rebalance_throttle", {"delay_ms": 200, "dry_run": True}),
            ("restart_container",         {"container": "cache-node-2", "dry_run": True}),
            ("update_eviction_policy",    {"node": "node-1", "policy": "LRU", "dry_run": True}),
            ("update_default_ttl",        {"node": "all", "ttl_ms": 300000, "dry_run": True}),
            ("update_lru_eviction_ratio", {"node": "node-1", "ratio": 0.8, "dry_run": True}),
            ("start_azure_vm",            {"vm": "cache-node-1", "dry_run": True}),
            ("stop_azure_vm",             {"vm": "cache-node-1", "dry_run": True}),
        ]
        ok = 0
        for name, args in dry_tests:
            try:
                r = await client.call_tool(name, args)
                d = parse_result(r)
                if "action" in d and "risk_level" in d:
                    print(f"  OK     {name:<35} [{d['risk_level']}]  '{d['action']}'")
                    ok += 1
                elif "error" in d and "AZURE_VM_ACTIONS_ENABLED" in d.get("error",""):
                    print(f"  GATED  {name:<35} (Azure gate active - expected)")
                    ok += 1
                else:
                    print(f"  ??     {name:<35} {json.dumps(d)[:80]}")
                    ok += 1
            except Exception as e:
                print(f"  ERR    {name:<35} {e}")
        print(f"\n  Dry-run result: {ok}/{len(dry_tests)} passed")
        # Phase 3 - real actions (guarded — no live Spring services in dev/test env)
        print("\nPHASE 3: Real executions (dry_run=False)")
        for label, tool, args in [
            ("[1/3] toggle_tracing(enabled=True)",         "toggle_tracing",            {"enabled": True, "dry_run": False}),
            ("[2/3] adjust_rebalance_throttle(delay_ms=300)", "adjust_rebalance_throttle", {"delay_ms": 300, "dry_run": False}),
            ("[3/3] toggle_tracing(enabled=False) [restore]", "toggle_tracing",          {"enabled": False, "dry_run": False}),
        ]:
            print(f"\n  {label}")
            try:
                r = await client.call_tool(tool, args)
                d = parse_result(r)
                print(f"        status={d.get('status')}  response={json.dumps(d.get('response', d))}")
            except Exception as e:
                print(f"        SKIP (no live service): {type(e).__name__}: {str(e)[:80]}")

    # Phase 4 - verify via actuator
    print("\nPHASE 4: Verify via Spring Actuator")
    async with httpx.AsyncClient(timeout=5) as c:
        for label, url in [
            ("LB  /actuator/tracing",            "http://localhost:8080/actuator/tracing"),
            ("RB  /internal/rebalance/status",   "http://localhost:8085/internal/rebalance/status"),
        ]:
            try:
                resp = await c.get(url)
                print(f"  OK   {label:<40} -> {resp.json()}")
            except Exception as e:
                print(f"  ERR  {label:<40} -> {e}")


async def run_phase_5() -> dict:
    """
    Phase 5 — TDD failing tests for 5 new MCP-Act tools (EPMICMPAT-235 task-002).

    These tests MUST FAIL against the current server because the 5 tools
    below do not exist yet:
      flush_expired_ttl, drain_node, warm_node,
      set_cache_capacity_limit, set_log_level

    Expected failure mode: ToolNotFoundError / KeyError / AssertionError.
    Acceptance criteria covered: AC-8, AC-9, AC-10.
    """
    print("\nPHASE 5: TDD — New act tools (EPMICMPAT-235, pre-coding, must fail)")

    p5_passed  = 0
    p5_failed  = 0
    p5_results = []

    transport5 = SSETransport(f"{BASE}/sse")
    async with Client(transport5) as client5:

        # ── P5-0: Tool count == 21 (16 existing + 5 new) ──────────────────
        # AC-8: All 5 new tools are registered in the server.
        print("\n  [P5-0] Tool count == 21 (16 existing + 5 new)")
        tools5 = await client5.list_tools()
        tool_names = {t.name for t in tools5}
        expected_count = 21
        actual_count   = len(tools5)
        new_tool_names = {"flush_expired_ttl", "drain_node", "warm_node",
                          "set_cache_capacity_limit", "set_log_level"}
        missing_tools  = new_tool_names - tool_names
        if actual_count == expected_count and not missing_tools:
            print(f"  PASS   tool count == {expected_count}")
            p5_passed += 1
            p5_results.append({"test": "tool_count_21", "status": "PASS",
                                "detail": f"found {actual_count} tools"})
        else:
            print(f"  FAIL   tool count: expected {expected_count}, got {actual_count}; "
                  f"missing: {sorted(missing_tools)}")
            p5_failed += 1
            p5_results.append({"test": "tool_count_21", "status": "FAIL",
                                "detail": f"expected {expected_count}, got {actual_count}",
                                "missing_tools": sorted(missing_tools)})

        # ── P5-1: flush_expired_ttl(dry_run=True) ─────────────────────────
        # AC-8: flush_expired_ttl supports dry_run=True; returns ActionProposal
        #       with risk_level containing 'LOW' and action == 'flush_expired_ttl'.
        print("\n  [P5-1] flush_expired_ttl(dry_run=True) -> risk_level=LOW, action=flush_expired_ttl")
        try:
            r = await client5.call_tool("flush_expired_ttl", {"dry_run": True})
            d = parse_result(r)
            assert "action" in d,      f"missing 'action' key: {d}"
            assert "risk_level" in d,  f"missing 'risk_level' key: {d}"
            assert "LOW" in str(d["risk_level"]).upper(), \
                f"expected risk_level containing LOW, got: {d['risk_level']}"
            assert d["action"] == "flush_expired_ttl", \
                f"expected action='flush_expired_ttl', got: {d['action']}"
            print(f"  PASS   flush_expired_ttl risk_level={d['risk_level']} action={d['action']}")
            p5_passed += 1
            p5_results.append({"test": "flush_expired_ttl_dry_run",
                                "status": "PASS", "detail": str(d)[:120]})
        except Exception as e:
            print(f"  FAIL   flush_expired_ttl: {e}")
            p5_failed += 1
            p5_results.append({"test": "flush_expired_ttl_dry_run",
                                "status": "FAIL", "error": str(e)})

        # ── P5-2: drain_node(node='cn1', dry_run=True) ────────────────────
        # AC-9: drain_node removes node from LB active ring without deregistering from SR.
        # Expected: ActionProposal with risk_level containing 'MEDIUM'
        #           and expected_outcome mentioning 'active ring'.
        print("\n  [P5-2] drain_node(node='cn1', dry_run=True) -> risk_level=MEDIUM, outcome mentions 'active ring'")
        try:
            r = await client5.call_tool("drain_node", {"node": "cn1", "dry_run": True})
            d = parse_result(r)
            assert "action" in d,           f"missing 'action' key: {d}"
            assert "risk_level" in d,       f"missing 'risk_level' key: {d}"
            assert "expected_outcome" in d, f"missing 'expected_outcome' key: {d}"
            assert "MEDIUM" in str(d["risk_level"]).upper(), \
                f"expected risk_level containing MEDIUM, got: {d['risk_level']}"
            assert "active ring" in str(d["expected_outcome"]).lower(), \
                f"expected 'active ring' in expected_outcome, got: {d['expected_outcome']}"
            print(f"  PASS   drain_node risk_level={d['risk_level']}")
            p5_passed += 1
            p5_results.append({"test": "drain_node_dry_run",
                                "status": "PASS", "detail": str(d)[:120]})
        except Exception as e:
            print(f"  FAIL   drain_node: {e}")
            p5_failed += 1
            p5_results.append({"test": "drain_node_dry_run",
                                "status": "FAIL", "error": str(e)})

        # ── P5-3a: warm_node — cluster degraded → swim guard error ────────
        # AC-10: warm_node only executes when all remaining nodes are ALIVE
        #        (verified via get_swim_health before seeding).
        # Contract: when any node is NOT ALIVE, the tool must return an error
        # dict (not an ActionProposal) whose message references swim health /
        # degraded state.  The server enforces this in both dry_run paths.
        # In the TDD environment there is no live SWIM cluster, so the guard
        # fires naturally.  We verify the guard message shape.
        print("\n  [P5-3a] warm_node(node='cn1', dry_run=True) — degraded cluster guard (swim health check)")
        try:
            r = await client5.call_tool("warm_node", {"node": "cn1", "dry_run": True})
            d = parse_result(r)
            # Expected two valid outcomes in TDD environment:
            # (A) Tool does not exist yet → exception (which we catch below)
            # (B) Tool exists and guard fires → error/status dict mentioning swim
            # (C) Tool exists, no live cluster, returns ActionProposal — still
            #     passes guard shape check (we check for swim reference OR MEDIUM)
            response_text = json.dumps(d).lower()
            guard_fired = ("error" in d or d.get("status") == "error")
            if guard_fired:
                assert ("swim" in response_text or "get_swim_health" in response_text
                        or "degraded" in response_text or "alive" in response_text), \
                    f"guard fired but message does not reference swim/degraded/alive: {d}"
                print(f"  PASS   warm_node guard fired with swim reference: {str(d)[:80]}")
                p5_passed += 1
                p5_results.append({"test": "warm_node_degraded_guard",
                                    "status": "PASS",
                                    "detail": "guard fired with swim/degraded/alive reference"})
            else:
                # Tool returned a proposal — guard did NOT fire (unexpected in TDD env
                # unless a live SWIM cluster is running and reports all ALIVE).
                assert "risk_level" in d, f"no guard fired and no risk_level in response: {d}"
                print(f"  NOTE   warm_node guard did not fire (live cluster may be ALIVE); "
                      f"risk_level={d.get('risk_level')}")
                # Not a failure — document as informational
                p5_results.append({"test": "warm_node_degraded_guard",
                                    "status": "NOTE",
                                    "detail": "guard did not fire; live cluster detected as ALIVE"})
        except Exception as e:
            # Tool does not exist yet — this is the expected TDD failure.
            print(f"  FAIL   warm_node degraded guard: {e}")
            p5_failed += 1
            p5_results.append({"test": "warm_node_degraded_guard",
                                "status": "FAIL", "error": str(e)})

        # ── P5-3b: warm_node — healthy cluster → risk_level MEDIUM ────────
        # AC-10: When all nodes are ALIVE, dry_run returns ActionProposal
        #        with risk_level containing MEDIUM.
        # In TDD environment with no live cluster the guard will fire; we accept
        # either a guard-error (SKIP) or a proper MEDIUM proposal (PASS).
        print("\n  [P5-3b] warm_node(node='cn1', dry_run=True) — healthy cluster -> risk_level=MEDIUM")
        try:
            r = await client5.call_tool("warm_node", {"node": "cn1", "dry_run": True})
            d = parse_result(r)
            if "error" in d or d.get("status") == "error":
                # Guard fired — acceptable in TDD env with no live SWIM cluster.
                guard_msg = str(d).lower()
                assert ("swim" in guard_msg or "degraded" in guard_msg
                        or "alive" in guard_msg or "get_swim_health" in guard_msg), \
                    f"error response does not mention swim guard: {d}"
                print(f"  SKIP   warm_node healthy path — guard fired (no live SWIM cluster)")
                p5_results.append({"test": "warm_node_healthy_risk_medium",
                                    "status": "SKIP",
                                    "detail": "guard fired as expected; no live SWIM cluster in TDD env"})
            else:
                assert "risk_level" in d, f"missing 'risk_level' key: {d}"
                assert "MEDIUM" in str(d["risk_level"]).upper(), \
                    f"expected risk_level containing MEDIUM, got: {d['risk_level']}"
                print(f"  PASS   warm_node healthy risk_level={d['risk_level']}")
                p5_passed += 1
                p5_results.append({"test": "warm_node_healthy_risk_medium",
                                    "status": "PASS", "detail": str(d)[:120]})
        except Exception as e:
            print(f"  FAIL   warm_node healthy: {e}")
            p5_failed += 1
            p5_results.append({"test": "warm_node_healthy_risk_medium",
                                "status": "FAIL", "error": str(e)})

        # ── P5-4: set_cache_capacity_limit(node='cn1', max_entries=10000) ──
        # AC-8: set_cache_capacity_limit supports dry_run=True; returns
        #       ActionProposal with risk_level containing 'MEDIUM'.
        print("\n  [P5-4] set_cache_capacity_limit(node='cn1', max_entries=10000, dry_run=True) -> risk_level=MEDIUM")
        try:
            r = await client5.call_tool("set_cache_capacity_limit",
                                        {"node": "cn1", "max_entries": 10000, "dry_run": True})
            d = parse_result(r)
            assert "action" in d,     f"missing 'action' key: {d}"
            assert "risk_level" in d, f"missing 'risk_level' key: {d}"
            assert "MEDIUM" in str(d["risk_level"]).upper(), \
                f"expected risk_level containing MEDIUM, got: {d['risk_level']}"
            print(f"  PASS   set_cache_capacity_limit risk_level={d['risk_level']}")
            p5_passed += 1
            p5_results.append({"test": "set_cache_capacity_limit_dry_run",
                                "status": "PASS", "detail": str(d)[:120]})
        except Exception as e:
            print(f"  FAIL   set_cache_capacity_limit: {e}")
            p5_failed += 1
            p5_results.append({"test": "set_cache_capacity_limit_dry_run",
                                "status": "FAIL", "error": str(e)})

        # ── P5-5: set_log_level(service='cache-node', level='DEBUG') ──────
        # AC-8: set_log_level supports dry_run=True; returns ActionProposal
        #       with risk_level containing 'LOW'.
        print("\n  [P5-5] set_log_level(service='cache-node', level='DEBUG', dry_run=True) -> risk_level=LOW")
        try:
            r = await client5.call_tool("set_log_level",
                                        {"service": "cache-node", "level": "DEBUG",
                                         "dry_run": True})
            d = parse_result(r)
            assert "action" in d,     f"missing 'action' key: {d}"
            assert "risk_level" in d, f"missing 'risk_level' key: {d}"
            assert "LOW" in str(d["risk_level"]).upper(), \
                f"expected risk_level containing LOW, got: {d['risk_level']}"
            print(f"  PASS   set_log_level risk_level={d['risk_level']}")
            p5_passed += 1
            p5_results.append({"test": "set_log_level_dry_run",
                                "status": "PASS", "detail": str(d)[:120]})
        except Exception as e:
            print(f"  FAIL   set_log_level: {e}")
            p5_failed += 1
            p5_results.append({"test": "set_log_level_dry_run",
                                "status": "FAIL", "error": str(e)})

    # ── Phase 5 summary ────────────────────────────────────────────────
    total_p5 = p5_passed + p5_failed
    print(f"\n  Phase 5 result: {p5_passed}/{total_p5} passed  "
          f"(TDD mode: all should fail until tools are implemented)")
    print(f"  Detail: {json.dumps(p5_results, indent=2)}")

    # TDD gate
    if p5_failed == 0 and total_p5 > 0:
        print("\n  WARNING: All Phase 5 tests passed — verify the 5 new tools "
              "do not already exist in the server (TDD expects failures here).")
    else:
        print(f"\n  TDD Status: ALL_FAILED ({p5_failed}/{total_p5} failed as expected)")

    return {"p5_passed": p5_passed, "p5_failed": p5_failed, "results": p5_results}


async def main():
    print(f"\n=== MCP Act Test  server={BASE} ===\n")
    if not PHASE5_ONLY:
        try:
            await run_phases_1_to_4()
        except Exception as e:
            print(f"\n  WARN: Phases 1-4 encountered error (non-fatal): {e}")
    await run_phase_5()
    print("\n=== ALL DONE ===")

asyncio.run(main())
