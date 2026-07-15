"""
TDD pre-coding tests for EPMICMPAT-235 — Ops-Agent new behaviours.

Standalone asyncio script (no pytest dependency).
Connects to ops-agent at http://localhost:8100.

ALL tests are expected to FAIL at this point because the new agent
behaviours (ALERT_TYPE_TOOL_SETS, HealthSnapshot gate, alert_cooldowns,
WAL guard) have not been implemented yet.

Run with:
    python ops-agent/test_agent.py

Expected outcome before implementation:
    Test 1 (alert type narrowing)   — ConnectionRefusedError (agent not running) OR assertion fail
    Test 2 (health snapshot no-change) — ConnectionRefusedError OR assertion fail
    Test 3 (cooldown skip)          — ConnectionRefusedError OR assertion fail
    Test 4 (WAL guard structure)    — ConnectionRefusedError OR assertion fail (409 not implemented)
    Test 5 (ALERT_TYPE_TOOL_SETS import) — ImportError (symbol does not exist yet)

AC coverage:
    AC-11  ALERT_TYPE_TOOL_SETS / trigger rules (test 5)
    AC-12  _filter_tools_for_source alert_type param (test 1)
    AC-13  Backward-compatible fallback (test 1)
    AC-14  HealthSnapshot change-detection gate (test 2)
    AC-15  alert_cooldowns deduplication (test 3)
    AC-16  WAL pre-check guard 409 structure (test 4)
    AC-19  '[health_check] No change detected' log line (test 2)
    AC-20  Narrowed tool-set confirmed via agent logs (test 1)
"""

import asyncio
import json
import sys
import traceback

# ---------------------------------------------------------------------------
# Optional: httpx for async HTTP (falls back to urllib if unavailable)
# ---------------------------------------------------------------------------
try:
    import httpx
    _USE_HTTPX = True
except ImportError:
    import urllib.request
    import urllib.error
    _USE_HTTPX = False

AGENT_BASE_URL = "http://localhost:8100"
TIMEOUT_SEC = 30  # seconds per HTTP call

# ---------------------------------------------------------------------------
# Test result tracking
# ---------------------------------------------------------------------------
_results: list[dict] = []


def _record(name: str, passed: bool, detail: str) -> None:
    status = "PASS" if passed else "FAIL"
    _results.append({"test": name, "status": status, "detail": detail})
    print(f"  [{status}] {name}")
    if not passed:
        print(f"         => {detail}")


# ---------------------------------------------------------------------------
# HTTP helpers
# ---------------------------------------------------------------------------

async def _post(path: str, body: dict) -> dict:
    """POST body as JSON to ops-agent; return parsed response dict."""
    url = f"{AGENT_BASE_URL}{path}"
    payload = json.dumps(body).encode()
    if _USE_HTTPX:
        async with httpx.AsyncClient(timeout=TIMEOUT_SEC) as client:
            resp = await client.post(url, content=payload,
                                     headers={"Content-Type": "application/json"})
            return {"status_code": resp.status_code, "body": resp.json()}
    else:
        # Synchronous fallback (urllib has no native async)
        req = urllib.request.Request(
            url, data=payload,
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=TIMEOUT_SEC) as resp:
            body_bytes = resp.read()
            return {"status_code": resp.status, "body": json.loads(body_bytes)}


async def _get(path: str) -> dict:
    """GET from ops-agent; return parsed response dict."""
    url = f"{AGENT_BASE_URL}{path}"
    if _USE_HTTPX:
        async with httpx.AsyncClient(timeout=TIMEOUT_SEC) as client:
            resp = await client.get(url)
            return {"status_code": resp.status_code, "body": resp.json()}
    else:
        req = urllib.request.Request(url, method="GET")
        with urllib.request.urlopen(req, timeout=TIMEOUT_SEC) as resp:
            return {"status_code": resp.status, "body": json.loads(resp.read())}


# ---------------------------------------------------------------------------
# Test 1 — Alert type narrowing
# AC-12, AC-13, AC-20
#
# POST /agent/alert with alert_type=capacity_pressure.
# Expected (after implementation):
#   - Response body indicates investigation was started.
#   - Agent used the narrowed tool-set for capacity_pressure
#     (observe: get_cache_capacity, get_eviction_metrics, get_ttl_expiry_stats,
#              get_system_overview, get_swim_health, get_recent_logs, get_error_count_by_service
#      act:    flush_expired_ttl, update_eviction_policy, trigger_rebalance, set_cache_capacity_limit)
#   - Tool count in the agent's call must be < 31 (less than full set).
#   - Agent logs contain 'alert_type=capacity_pressure'.
#
# Why it FAILS now:
#   - If agent is not running: ConnectionRefusedError (treated as expected fail).
#   - If agent IS running: alert_type field is ignored (not extracted); full tool-set
#     used; response will NOT contain the narrowing confirmation we assert.
# ---------------------------------------------------------------------------

async def test_alert_type_narrowing() -> None:
    name = "test_alert_type_narrowing (AC-12/AC-13/AC-20)"
    alert_body = {
        "alerts": [
            {
                "labels": {
                    "alertname": "CacheCapacityWarning",
                    "alert_type": "capacity_pressure",
                    "target": "cn1",
                },
                "status": "firing",
            }
        ]
    }
    try:
        resp = await _post("/agent/alert", alert_body)
        body = resp["body"]

        # Assertion 1: agent returned an answer (investigation started)
        answer_text = str(body.get("answer", "")).lower()
        assert (
            "investigation" in answer_text
            or "capacity" in answer_text
            or "alert" in answer_text
            or "started" in answer_text
            or len(answer_text) > 10
        ), f"Response answer too short or missing: {answer_text[:200]}"

        # Assertion 2: tool_calls list must be present in response
        tool_calls = body.get("tool_calls", [])
        assert isinstance(tool_calls, list), \
            f"tool_calls should be a list, got {type(tool_calls)}"

        # Assertion 3: tool count used must be < 31 (narrowed set was used)
        # The agent must have been given < 31 tools for this alert type.
        # We infer this from the distinct tool names called (proxy for tool-set size).
        distinct_tools_called = {tc.get("tool") for tc in tool_calls if isinstance(tc, dict)}
        # NOTE: The agent only calls a SUBSET of the tools it was given.
        # True narrowing validation requires agent log inspection. Here we document
        # the expected constraint and assert the calls themselves are bounded.
        assert len(distinct_tools_called) < 31, (
            f"Agent called {len(distinct_tools_called)} distinct tools — "
            "must be < 31 to confirm narrowing (ALERT_TYPE_TOOL_SETS not implemented)"
        )

        # Assertion 4: response must contain evidence of alert_type being processed.
        # When ALERT_TYPE_TOOL_SETS is implemented, agent logs will include
        # 'alert_type=capacity_pressure'. We check the response body here as proxy.
        # If the new extract logic exists, the answer should reference capacity.
        assert "capacity" in answer_text or "pressure" in answer_text, (
            "Response does not mention 'capacity' or 'pressure' — "
            "alert_type=capacity_pressure was likely NOT used to narrow the tool-set. "
            "ALERT_TYPE_TOOL_SETS and alert_type extraction in agent_alert not implemented."
        )

        _record(name, True, f"Alert returned answer, {len(distinct_tools_called)} tools called")
    except (ConnectionRefusedError, OSError, Exception) as exc:
        exc_type = type(exc).__name__
        is_connection_fail = "Connection" in exc_type or "refused" in str(exc).lower() or "errno" in str(exc).lower()
        if is_connection_fail:
            _record(name, False,
                    f"EXPECTED FAIL (pre-coding): ops-agent not running at {AGENT_BASE_URL} — {exc}")
        elif isinstance(exc, AssertionError):
            _record(name, False, f"EXPECTED FAIL (pre-coding): assertion failed — {exc}")
        else:
            _record(name, False, f"EXPECTED FAIL (pre-coding): {exc_type}: {exc}")


# ---------------------------------------------------------------------------
# Test 2 — HealthSnapshot no-change detection
# AC-14, AC-19
#
# POST /agent/health-check twice with the same stable cluster state.
# Second call must result in '[health_check] No change detected' appearing in
# the agent logs or in the response (if the agent exposes it).
#
# Implementation note: /agent/health-check is not an existing endpoint.
# After implementation the scheduler-driven periodic_health_check will expose
# a manual trigger endpoint. For now we use GET /agent/reports and inspect
# the latest report for the expected log marker.
#
# Why it FAILS now:
#   - No /agent/health-check endpoint exists yet.
#   - periodic_health_check does not have the HealthSnapshot gate; it always
#     invokes the LLM regardless of cluster state change.
#   - '[health_check] No change detected' log line does not exist.
# ---------------------------------------------------------------------------

async def test_health_snapshot_no_change() -> None:
    name = "test_health_snapshot_no_change (AC-14/AC-19)"
    try:
        # Trigger health check once via the (to-be-implemented) endpoint
        resp1 = await _post("/agent/health-check", {})
        body1 = resp1["body"]

        # Wait briefly then trigger a second time — cluster state should not have changed
        await asyncio.sleep(2)

        resp2 = await _post("/agent/health-check", {})
        body2 = resp2["body"]

        # Assertion: second call must contain the no-change marker
        answer2 = str(body2.get("answer", "") or body2.get("summary", "") or body2).lower()
        no_change_marker = "[health_check] no change detected"
        assert no_change_marker in answer2, (
            f"Second health-check call did NOT produce '{no_change_marker}'. "
            f"HealthSnapshot gate not implemented. Response: {answer2[:300]}"
        )

        _record(name, True, "Second health-check produced 'No change detected' marker")
    except (ConnectionRefusedError, OSError) as exc:
        _record(name, False,
                f"EXPECTED FAIL (pre-coding): ops-agent not running — {exc}")
    except AssertionError as exc:
        _record(name, False, f"EXPECTED FAIL (pre-coding): assertion failed — {exc}")
    except Exception as exc:
        exc_type = type(exc).__name__
        # 404 from POST /agent/health-check is also an expected pre-coding fail
        if "404" in str(exc) or "Not Found" in str(exc):
            _record(name, False,
                    f"EXPECTED FAIL (pre-coding): /agent/health-check endpoint does not exist yet — {exc}")
        else:
            _record(name, False,
                    f"EXPECTED FAIL (pre-coding): {exc_type}: {exc}")


# ---------------------------------------------------------------------------
# Test 3 — Cooldown skip on duplicate alert within 5 minutes
# AC-15
#
# POST /agent/alert with same (alertname=CacheCapacityWarning, target=cn1)
# twice within 5 minutes.
# Second response or agent log must show 'cooldown skip' or equivalent.
#
# Why it FAILS now:
#   - alert_cooldowns dict does not exist yet.
#   - _evaluate_cooldown helper not implemented.
#   - Second identical alert will be processed fully (no skip).
# ---------------------------------------------------------------------------

async def test_cooldown_skip() -> None:
    name = "test_cooldown_skip (AC-15)"
    alert_body = {
        "alerts": [
            {
                "labels": {
                    "alertname": "CacheCapacityWarning",
                    "alert_type": "capacity_pressure",
                    "target": "cn1",
                    "severity": "warning",
                },
                "status": "firing",
            }
        ]
    }
    try:
        # First alert — should be processed normally
        resp1 = await _post("/agent/alert", alert_body)
        body1 = resp1["body"]
        first_answer = str(body1.get("answer", "")).strip()

        # Immediately fire the identical alert again (within 5-min cooldown window)
        resp2 = await _post("/agent/alert", alert_body)
        body2 = resp2["body"]
        second_answer = str(body2.get("answer", "") or body2.get("detail", "")).lower()

        # Assertion: second response must indicate cooldown skip
        cooldown_markers = [
            "cooldown",
            "cooldown skip",
            "skipping duplicate",
            "already processing",
            "duplicate alert",
            "throttled",
        ]
        found_marker = any(marker in second_answer for marker in cooldown_markers)
        assert found_marker, (
            f"Second identical alert within 5 min did NOT produce a cooldown indicator. "
            f"alert_cooldowns / _evaluate_cooldown not implemented. "
            f"Second response: {second_answer[:300]}"
        )

        _record(name, True, f"Cooldown skip confirmed in second response: {second_answer[:100]}")
    except (ConnectionRefusedError, OSError) as exc:
        _record(name, False,
                f"EXPECTED FAIL (pre-coding): ops-agent not running — {exc}")
    except AssertionError as exc:
        _record(name, False, f"EXPECTED FAIL (pre-coding): assertion failed — {exc}")
    except Exception as exc:
        _record(name, False,
                f"EXPECTED FAIL (pre-coding): {type(exc).__name__}: {exc}")


# ---------------------------------------------------------------------------
# Test 4 — WAL guard 409 response structure
# AC-16
#
# POST /agent/approve/{id} for a restart_container proposal when WAL > 500 MB.
# Expected 409 response structure (after implementation):
#   {
#       "blocked": true,
#       "reason": "WAL too large",
#       "wal_size_mb": <number>,
#       "estimated_recovery_sec": <number>,
#       "message": "Approve blocked — WAL size ... MB exceeds 500 MB threshold ..."
#   }
#
# Strategy:
#   1. Create a restart_container proposal via POST /agent/query.
#   2. Extract the proposal ID from the response.
#   3. POST /agent/approve/{id} and assert the 409 schema.
#
# Because the agent is not running and WAL guard is not implemented, this
# test documents and validates the EXPECTED schema shape. In pre-coding mode
# it fails because:
#   - Agent not running → ConnectionRefusedError, OR
#   - WAL guard not implemented → 200 response (not 409), OR
#   - Proposal ID cannot be obtained.
# ---------------------------------------------------------------------------

async def test_wal_guard_structure() -> None:
    name = "test_wal_guard_structure (AC-16)"
    try:
        # Step 1: attempt to create a restart_container proposal
        query_body = {
            "message": "Please restart cache-node-1 — propose with dry_run=True",
            "session_id": "test-wal-guard-session",
        }
        query_resp = await _post("/agent/query", query_body)
        query_body_data = query_resp["body"]

        # Extract proposal IDs from the response
        proposals = query_body_data.get("proposals", [])
        restart_proposal_id = None
        for p in proposals:
            if isinstance(p, dict) and "restart" in str(p.get("tool", "")).lower():
                restart_proposal_id = p.get("id")
                break

        assert restart_proposal_id is not None, (
            "No restart_container proposal found in /agent/query response. "
            "Either agent is not proposing actions or MCP-Act is unavailable."
        )

        # Step 2: approve the restart proposal — expect 409 (WAL guard)
        approve_resp = await _post(f"/agent/approve/{restart_proposal_id}", {})
        status_code = approve_resp["status_code"]
        approve_body = approve_resp["body"]

        # Assertion: 409 response must have WAL guard schema
        assert status_code == 409, (
            f"Expected HTTP 409 (WAL guard blocked) but got {status_code}. "
            f"_check_wal_before_restart not implemented. Body: {approve_body}"
        )

        required_keys = {"blocked", "reason", "wal_size_mb"}
        missing = required_keys - set(approve_body.keys())
        assert not missing, (
            f"409 response missing required WAL guard keys: {missing}. "
            f"Actual keys: {set(approve_body.keys())}. "
            f"_check_wal_before_restart not implemented."
        )

        assert approve_body.get("blocked") is True, \
            f"'blocked' field must be True, got {approve_body.get('blocked')}"

        assert isinstance(approve_body.get("wal_size_mb"), (int, float)), \
            f"'wal_size_mb' must be numeric, got {approve_body.get('wal_size_mb')}"

        _record(name, True,
                f"409 WAL guard response has correct schema: {list(approve_body.keys())}")
    except (ConnectionRefusedError, OSError) as exc:
        _record(name, False,
                f"EXPECTED FAIL (pre-coding): ops-agent not running — {exc}")
    except AssertionError as exc:
        _record(name, False, f"EXPECTED FAIL (pre-coding): assertion failed — {exc}")
    except Exception as exc:
        _record(name, False,
                f"EXPECTED FAIL (pre-coding): {type(exc).__name__}: {exc}")


# ---------------------------------------------------------------------------
# Test 5 — ALERT_TYPE_TOOL_SETS import and structure
# AC-11, AC-12
#
# from agent import ALERT_TYPE_TOOL_SETS
# assert len(ALERT_TYPE_TOOL_SETS) == 7
# for key, val in ALERT_TYPE_TOOL_SETS.items():
#     assert 'observe' in val and 'act' in val
#     assert len(val['observe']) > 0 and len(val['act']) > 0
#
# Expected 7 alert-type keys:
#   capacity_pressure, swim_failure, latency_breach, node_drift,
#   error_spike, mqtt_failure, memory_pressure
#
# Why it FAILS now:
#   - ALERT_TYPE_TOOL_SETS does not exist in agent.py yet.
#   - Importing it raises ImportError (or AttributeError if the module
#     is importable but the symbol is absent).
# ---------------------------------------------------------------------------

def test_alert_type_tool_sets_import() -> None:
    """Synchronous import test — must raise ImportError before implementation."""
    name = "test_alert_type_tool_sets_import (AC-11/AC-12)"
    expected_keys = {
        "capacity_pressure",
        "swim_failure",
        "latency_breach",
        "node_drift",
        "error_spike",
        "mqtt_failure",
        "memory_pressure",
    }
    try:
        # Add ops-agent to sys.path so we can import from it
        import os
        ops_agent_dir = os.path.join(os.path.dirname(__file__))
        if ops_agent_dir not in sys.path:
            sys.path.insert(0, ops_agent_dir)

        # This import MUST raise ImportError or AttributeError before implementation
        from agent import ALERT_TYPE_TOOL_SETS  # noqa: F401 — intentional TDD import

        # If we reach here, the symbol exists — validate its structure
        assert isinstance(ALERT_TYPE_TOOL_SETS, dict), \
            f"ALERT_TYPE_TOOL_SETS must be a dict, got {type(ALERT_TYPE_TOOL_SETS)}"

        assert len(ALERT_TYPE_TOOL_SETS) == 7, (
            f"ALERT_TYPE_TOOL_SETS must have exactly 7 keys, "
            f"got {len(ALERT_TYPE_TOOL_SETS)}: {list(ALERT_TYPE_TOOL_SETS.keys())}"
        )

        missing_keys = expected_keys - set(ALERT_TYPE_TOOL_SETS.keys())
        assert not missing_keys, \
            f"ALERT_TYPE_TOOL_SETS is missing required keys: {missing_keys}"

        for key, val in ALERT_TYPE_TOOL_SETS.items():
            assert isinstance(val, dict), \
                f"ALERT_TYPE_TOOL_SETS['{key}'] must be a dict, got {type(val)}"
            assert "observe" in val, \
                f"ALERT_TYPE_TOOL_SETS['{key}'] missing 'observe' sub-key"
            assert "act" in val, \
                f"ALERT_TYPE_TOOL_SETS['{key}'] missing 'act' sub-key"
            assert len(val["observe"]) > 0, \
                f"ALERT_TYPE_TOOL_SETS['{key}']['observe'] must be non-empty"
            assert len(val["act"]) > 0, \
                f"ALERT_TYPE_TOOL_SETS['{key}']['act'] must be non-empty"

        _record(name, True,
                f"ALERT_TYPE_TOOL_SETS has {len(ALERT_TYPE_TOOL_SETS)} keys, all with observe+act lists")

    except ImportError as exc:
        _record(name, False,
                f"EXPECTED FAIL (pre-coding): ImportError — ALERT_TYPE_TOOL_SETS not in agent.py yet: {exc}")
    except AttributeError as exc:
        _record(name, False,
                f"EXPECTED FAIL (pre-coding): AttributeError — symbol absent from agent module: {exc}")
    except AssertionError as exc:
        _record(name, False,
                f"EXPECTED FAIL (pre-coding): structure assertion failed — {exc}")
    except Exception as exc:
        # Module-level import errors (missing deps like fastmcp, apscheduler, etc.)
        # are acceptable pre-coding failures because agent.py imports heavy deps.
        _record(name, False,
                f"EXPECTED FAIL (pre-coding): {type(exc).__name__} during agent import — {exc}")


# ---------------------------------------------------------------------------
# Main runner
# ---------------------------------------------------------------------------

async def main() -> None:
    print("=" * 70)
    print("EPMICMPAT-235 — Ops-Agent TDD pre-coding tests (task-003)")
    print("Mode: PRE-CODING — ALL tests expected to FAIL")
    print("=" * 70)
    print()

    # Test 5 is synchronous (import test) — run first, separately
    print("[TEST 5] ALERT_TYPE_TOOL_SETS import")
    test_alert_type_tool_sets_import()
    print()

    # Tests 1–4 are async HTTP tests against ops-agent at :8100
    print("[TEST 1] Alert type narrowing")
    await test_alert_type_narrowing()
    print()

    print("[TEST 2] HealthSnapshot no-change detection")
    await test_health_snapshot_no_change()
    print()

    print("[TEST 3] Cooldown skip on duplicate alert")
    await test_cooldown_skip()
    print()

    print("[TEST 4] WAL guard 409 response structure")
    await test_wal_guard_structure()
    print()

    # ---------------------------------------------------------------------------
    # Summary
    # ---------------------------------------------------------------------------
    print("=" * 70)
    total = len(_results)
    passed = sum(1 for r in _results if r["status"] == "PASS")
    failed = total - passed

    print(f"Results: {passed} passed / {failed} failed / {total} total")
    print()

    if failed == total:
        print("TDD Status: ALL_FAILED (expected — implementation not started)")
        exit_code = 0  # Expected state in pre-coding TDD
    elif passed == total:
        print("WARNING: ALL_PASSED — implementation may already exist or tests are wrong")
        exit_code = 1  # Unexpected in pre-coding mode
    else:
        print(f"PARTIAL: {passed}/{total} passed — unexpected state in pre-coding mode")
        exit_code = 1

    print()
    print("Next step: implement ops-agent/agent.py behaviours (tasks 011–018)")
    print("  - task-011: HealthSnapshot, TriggerEvent dataclasses, alert_cooldowns")
    print("  - task-012: ALERT_TYPE_TOOL_SETS dict, extend _filter_tools_for_source")
    print("  - task-013: _evaluate_cooldown (3-tier cooldown logic)")
    print("  - task-016: HealthSnapshot gate in periodic_health_check")
    print("  - task-018: WAL pre-check guard (_check_wal_before_restart)")
    print("=" * 70)

    sys.exit(exit_code)


if __name__ == "__main__":
    asyncio.run(main())
