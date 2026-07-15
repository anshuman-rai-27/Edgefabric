"""
Ops Agent — EdgeFabric Atlas (Phase 4)
=======================================
AI-driven operations agent using pluggable LLM providers + MCP Observe + MCP Act.

Start:
  python agent.py
  python agent.py --llm-provider groq --llm-api-key gsk_... --mcp-observe-url http://localhost:8200/sse --mcp-act-url http://localhost:8300/sse

Port: 8100
"""

import asyncio
import json
import logging
import os
import uuid
from contextlib import asynccontextmanager
from datetime import datetime, timezone
from typing import Optional

from apscheduler.schedulers.asyncio import AsyncIOScheduler
from fastapi import FastAPI, Request, BackgroundTasks
from fastapi.responses import HTMLResponse, JSONResponse, StreamingResponse
from fastapi.templating import Jinja2Templates

import runtime
from health import periodic_health_check, alert_cooldowns, _evaluate_cooldown, _apply_escalation
from loop import _run_agent_loop
from models import QueryRequest, AlertRequest, ModelSwitch
from proposals import (
    _check_wal_before_restart,
    _execute_action,
    _verify_action,
    PROPOSAL_EXPIRY_SEC,
    VERIFICATION_DELAY,
)
from sessions import sessions, _get_or_create_session
from state import health_reports, pending_proposals, action_history, query_history
from tools import ALERT_TYPE_TOOL_SETS  # re-exported for test_agent.py backward compatibility
from config import cfg
from providers import create_provider

logger = logging.getLogger(__name__)

# ─────────────────────────────────────────────────────────────────────────────
# FastAPI app
# ─────────────────────────────────────────────────────────────────────────────

scheduler = AsyncIOScheduler()


@asynccontextmanager
async def lifespan(app: FastAPI):
    print("alert_cooldowns initialized empty — cooldown state not persisted across restarts")
    scheduler.add_job(periodic_health_check, "interval", minutes=runtime.ARGS.monitor_interval, id="health_monitor")
    scheduler.start()
    await asyncio.sleep(5)
    asyncio.create_task(periodic_health_check())
    yield
    scheduler.shutdown()


app = FastAPI(title="EdgeFabric Ops Agent", version="1.0.0", lifespan=lifespan)
templates = Jinja2Templates(directory=os.path.join(os.path.dirname(__file__), "templates"))


# ── REST Endpoints ────────────────────────────────────────────────────────────

@app.get("/health")
async def health():
    return {
        "status": "ok",
        "agent": "ops-agent",
        "provider": runtime.ARGS.llm_provider,
        "model": runtime.llm_provider.model_name,
    }


@app.get("/agent/status")
async def agent_status():
    verified = sum(
        1 for a in action_history
        if isinstance(a.get("verification"), dict)
        and a["verification"].get("resolved") == "RESOLVED"
    )
    unresolved = sum(
        1 for a in action_history
        if isinstance(a.get("verification"), dict)
        and a["verification"].get("resolved") in ("NOT_RESOLVED", "PARTIAL")
    )
    return {
        "latest_report": health_reports[0] if health_reports else None,
        "pending_proposals": len(pending_proposals),
        "total_reports": len(health_reports),
        "total_actions": len(action_history),
        "verified_resolved": verified,
        "verified_unresolved": unresolved,
        "monitor_interval_min": runtime.ARGS.monitor_interval,
        "model": runtime.llm_provider.model_name,
    }


@app.post("/agent/query")
async def agent_query(req: QueryRequest):
    session_id, _ = _get_or_create_session(req.session_id)
    result = await _run_agent_loop(req.message, use_act_tools=True, source="chat", session_id=session_id)
    entry = {
        "id": str(uuid.uuid4())[:8],
        "timestamp": datetime.now(timezone.utc).isoformat(),
        "query": req.message,
        "session_id": session_id,
        **result,
    }
    query_history.insert(0, entry)
    if len(query_history) > 100:
        query_history.pop()
    return entry


@app.get("/agent/query/stream")
async def agent_query_stream(
    message: str,
    session_id: str | None = None,
    source: str = "chat",
):
    """SSE streaming endpoint for real-time tool usage visibility.

    source: "chat" (default) | "verification" | "health_check" | "alert"
    When source="verification" the agent runs OBSERVE-only.
    """
    queue = asyncio.Queue()
    resolved_session_id, _ = _get_or_create_session(session_id)
    use_act = source != "verification"

    async def run_and_store():
        result = await _run_agent_loop(
            message, use_act_tools=use_act, event_queue=queue,
            source=source, session_id=resolved_session_id,
        )
        entry = {
            "id": str(uuid.uuid4())[:8],
            "timestamp": datetime.now(timezone.utc).isoformat(),
            "query": message,
            "session_id": resolved_session_id,
            **result,
        }
        query_history.insert(0, entry)
        if len(query_history) > 100:
            query_history.pop()
        await queue.put(None)

    async def event_generator():
        task = asyncio.create_task(run_and_store())
        try:
            while True:
                event = await queue.get()
                if event is None:
                    break
                yield f"data: {json.dumps(event, default=str)}\n\n"
        except asyncio.CancelledError:
            task.cancel()

    return StreamingResponse(
        event_generator(),
        media_type="text/event-stream",
        headers={
            "Cache-Control": "no-cache",
            "X-Accel-Buffering": "no",
            "Connection": "keep-alive",
        },
    )


async def _process_alert(req: AlertRequest) -> None:
    alert_desc = json.dumps(req.alerts[:3], default=str) if req.alerts else f"Alert fired: {req.commonLabels}"

    first_alert_labels = (req.alerts[0].get("labels", {}) if req.alerts else {})
    alert_data = req.alerts[0] if req.alerts else {}
    alert_name = (
        alert_data.get("alertname", "")
        or first_alert_labels.get("alertname", "")
        or req.commonLabels.get("alertname", "")
    )
    target = (
        first_alert_labels.get("target", "")
        or first_alert_labels.get("instance", "")
        or req.commonLabels.get("target", "")
        or req.commonLabels.get("instance", "unknown")
    )

    logger.info("[alert:recv] alertname=%s target=%s alerts_count=%d", alert_name, target, len(req.alerts))

    cooldown = _evaluate_cooldown(alert_name, target)
    if cooldown.get("skip"):
        logger.info("[alert:cooldown] SKIPPED alertname=%s target=%s reason=%s", alert_name, target, cooldown["reason"])
        return

    alert_type: Optional[str] = (
        first_alert_labels.get("alert_type")
        or req.commonLabels.get("alert_type")
        or None
    )

    cooldown_history = alert_cooldowns.get((alert_name, target), [])
    escalation_level = min(len(cooldown_history) // 2, 3)
    escalation_config = _apply_escalation(alert_type, escalation_level)

    logger.info(
        "[alert:dispatch] alertname=%s target=%s alert_type=%s escalation_level=%d",
        alert_name, target, alert_type or "none", escalation_level,
    )

    prompt = f"ALERT PAYLOAD:\n{alert_desc}"
    try:
        result = await _run_agent_loop(
            prompt, use_act_tools=True, source="alert", alert_type=escalation_config.get("alert_type")
        )
    except Exception as exc:
        logger.error("[alert:error] alertname=%s target=%s error=%s", alert_name, target, exc, exc_info=True)
        return

    logger.info("[alert:done] alertname=%s target=%s proposals=%d", alert_name, target, len(result.get("proposals", [])))
    entry = {
        "id": str(uuid.uuid4())[:8],
        "timestamp": datetime.now(timezone.utc).isoformat(),
        "alert": alert_desc,
        **result,
    }
    query_history.insert(0, entry)


@app.post("/agent/alert", status_code=202)
async def agent_alert(req: AlertRequest, background_tasks: BackgroundTasks):
    logger.info("[alert:webhook] received %d alert(s) from Alertmanager — queuing background task", len(req.alerts))
    background_tasks.add_task(_process_alert, req)
    return {"status": "accepted"}


@app.post("/agent/approve/{proposal_id}")
async def approve_proposal(proposal_id: str, background_tasks: BackgroundTasks, force: bool = False):
    proposal = pending_proposals.get(proposal_id)
    if not proposal:
        return JSONResponse(status_code=404, content={"error": "Proposal not found or expired"})
    if proposal["status"] != "pending":
        return JSONResponse(status_code=400, content={"error": f"Proposal already {proposal['status']}"})

    created = datetime.fromisoformat(proposal["created_at"])
    if (datetime.now(timezone.utc) - created).total_seconds() > PROPOSAL_EXPIRY_SEC:
        proposal["status"] = "expired"
        return JSONResponse(status_code=400, content={"error": "Proposal expired"})

    wal_block = await _check_wal_before_restart(proposal, force)
    if wal_block is not None:
        return wal_block

    try:
        # Capture a pre-action system snapshot so verification has a before/after baseline.
        # Non-fatal — if mcp-observe is unreachable we still execute the action.
        pre_snapshot = None
        try:
            async with Client(SSETransport(runtime.ARGS.mcp_observe_url)) as _mcp_obs:
                _raw = await _mcp_obs.call_tool("get_system_overview", {})
                pre_snapshot = json.dumps(_raw, default=str)[:2000]
        except Exception:
            pass

        exec_result = await _execute_action(proposal)
        proposal["status"] = "approved"
        proposal["execution"] = exec_result

        action_record = {**proposal, **exec_result, "verification": None}
        action_history.insert(0, action_record)
        if len(action_history) > 100:
            action_history.pop()

        del pending_proposals[proposal_id]

        delay = VERIFICATION_DELAY.get(proposal.get("tool", ""), 60)
        background_tasks.add_task(_verify_action, proposal, action_record)

        return {
            "status": "executed",
            "result": exec_result,
            "verification": f"Scheduled in {delay}s — check GET /agent/history for result",
        }
    except Exception as e:
        proposal["status"] = "failed"
        return JSONResponse(status_code=500, content={"error": str(e)})


@app.post("/agent/reject/{proposal_id}")
async def reject_proposal(proposal_id: str):
    proposal = pending_proposals.get(proposal_id)
    if not proposal:
        return JSONResponse(status_code=404, content={"error": "Proposal not found"})
    proposal["status"] = "rejected"
    del pending_proposals[proposal_id]
    return {"status": "rejected", "id": proposal_id}


@app.get("/agent/proposals")
async def get_proposals():
    now = datetime.now(timezone.utc)
    expired = [
        pid for pid, p in pending_proposals.items()
        if (now - datetime.fromisoformat(p["created_at"])).total_seconds() > PROPOSAL_EXPIRY_SEC
    ]
    for pid in expired:
        pending_proposals[pid]["status"] = "expired"
        del pending_proposals[pid]
    return list(pending_proposals.values())


@app.get("/agent/reports")
async def get_reports():
    return health_reports[:20]


@app.get("/agent/history")
async def get_history():
    return action_history[:30]


@app.get("/agent/queries")
async def get_queries():
    return query_history[:20]


# ── Session management ────────────────────────────────────────────────────────

@app.get("/agent/sessions")
async def list_sessions():
    now = datetime.now(timezone.utc)
    return sorted(
        [
            {
                "session_id": sid,
                "turns":      len(s["messages"]) // 2,
                "proposals":  s["proposals"],
                "last_active": s["last_active"].isoformat(),
                "idle_min":   round((now - s["last_active"]).total_seconds() / 60, 1),
            }
            for sid, s in sessions.items()
        ],
        key=lambda x: x["last_active"],
        reverse=True,
    )


@app.delete("/agent/sessions/{session_id}")
async def clear_session(session_id: str):
    if session_id in sessions:
        del sessions[session_id]
        return {"status": "cleared", "session_id": session_id}
    return JSONResponse(status_code=404, content={"error": "Session not found"})


# ── Model management ──────────────────────────────────────────────────────────

@app.get("/agent/models")
async def list_models():
    try:
        models = await runtime.llm_provider.list_models()
        return {
            "current_model": runtime.llm_provider.model_name,
            "provider": runtime.ARGS.llm_provider,
            "models": models,
        }
    except Exception as e:
        return JSONResponse(
            {"error": str(e), "hint": "Model listing may not be supported by this provider."},
            status_code=500,
        )


@app.put("/agent/model")
async def switch_model(body: ModelSwitch):
    """Switch the active model at runtime (EPAM Dial only — same provider)."""
    old = runtime.llm_provider.model_name
    try:
        kw = cfg.provider_kwargs(runtime.ARGS.llm_provider)
        kw["model"] = body.model_id
        if runtime.ARGS.llm_api_key:
            kw["api_key"] = runtime.ARGS.llm_api_key
        runtime.llm_provider = create_provider(runtime.ARGS.llm_provider, **kw)
        return {"status": "switched", "old_model": old, "new_model": runtime.llm_provider.model_name}
    except Exception as e:
        return JSONResponse({"error": str(e)}, status_code=500)


# ── Web UI ────────────────────────────────────────────────────────────────────

@app.get("/", response_class=HTMLResponse)
async def ui_dashboard(request: Request):
    return templates.TemplateResponse(request=request, name="dashboard.html")


# ─────────────────────────────────────────────────────────────────────────────
# Entry point
# ─────────────────────────────────────────────────────────────────────────────

if __name__ == "__main__":
    import uvicorn
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)s [%(name)s] %(message)s",
        datefmt="%Y-%m-%dT%H:%M:%S",
    )
    uvicorn.run("agent:app", host="0.0.0.0", port=runtime.ARGS.port, reload=False)
