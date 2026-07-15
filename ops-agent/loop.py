"""Core agentic tool-calling loop and live context builder.

Three-layer context architecture:
  Layer 1 — system prompt:    permanent architecture knowledge + rules
  Layer 2 — live context:     cluster snapshot fetched fresh before every LLM call
  Layer 3 — trigger prefix:   per-mode instruction prefix from TRIGGER_PROMPTS
"""

import asyncio
import json
import logging
import uuid
from datetime import datetime, timezone
from typing import Optional

from fastmcp import Client
from fastmcp.client.transports import SSETransport

import runtime
from prompts import load_system_prompt, TRIGGER_PROMPTS
from sessions import sessions, _save_session_turn
from state import pending_proposals
from tools import _filter_tools_for_source

logger = logging.getLogger(__name__)

MAX_TOOL_ROUNDS = 8
# Only one LLM loop runs at a time — prevents simultaneous health-check + alert
# calls from bursting the rate limit on quota-constrained providers (e.g. EPAM DIAL).
_llm_semaphore = asyncio.Semaphore(1)
COMPRESS_AFTER_ROUNDS = 5   # compress history after this many tool-calling rounds

_STATIC_SYSTEM_PROMPT: str | None = None


def _get_system_prompt() -> str:
    global _STATIC_SYSTEM_PROMPT
    if _STATIC_SYSTEM_PROMPT is None:
        _STATIC_SYSTEM_PROMPT = load_system_prompt()
    return _STATIC_SYSTEM_PROMPT


def _compress_message_history(messages: list[dict], keep_last_n_rounds: int = 2) -> list[dict]:
    """Compress older tool-call / tool-result pairs into a single summary message.

    The system message and session history (user/assistant text turns) are never
    touched. Only the within-request assistant+tool pairs from round 1..N-keep are
    compressed, reducing context window usage on long investigations.
    """
    structural: list[dict] = []
    round_msgs: list[dict] = []

    for msg in messages:
        is_tool_round = (
            (msg["role"] == "assistant" and msg.get("tool_calls"))
            or msg["role"] == "tool"
        )
        if is_tool_round:
            round_msgs.append(msg)
        else:
            structural.append(msg)

    if len(round_msgs) == 0:
        return messages

    pairs: list[tuple[dict, list[dict]]] = []
    i = 0
    while i < len(round_msgs):
        if round_msgs[i]["role"] == "assistant" and round_msgs[i].get("tool_calls"):
            asst = round_msgs[i]
            results = []
            i += 1
            while i < len(round_msgs) and round_msgs[i]["role"] == "tool":
                results.append(round_msgs[i])
                i += 1
            pairs.append((asst, results))
        else:
            i += 1

    compress_count = max(0, len(pairs) - keep_last_n_rounds)
    if compress_count == 0:
        return messages

    summary_lines = ["[Compressed earlier investigation rounds]"]
    for asst, results in pairs[:compress_count]:
        for tc in asst.get("tool_calls", []):
            fn = tc.get("function", {})
            tool_name = fn.get("name", "?")
            result_content = next(
                (r["content"] for r in results if r.get("tool_call_id") == tc.get("id")), ""
            )
            trimmed = str(result_content)[:200].replace("\n", " ")
            summary_lines.append(f"  • {tool_name}() → {trimmed}…")

    compressed_msg = {"role": "user", "content": "\n".join(summary_lines)}

    recent_msgs: list[dict] = []
    for asst, results in pairs[compress_count:]:
        recent_msgs.append(asst)
        recent_msgs.extend(results)

    return structural + [compressed_msg] + recent_msgs


async def _build_live_context(mcp_observe) -> str:
    """Fetch a live system snapshot and format it as the Layer 2 context message.

    Called once per agent invocation AFTER connecting to MCP Observe, BEFORE the
    first LLM call. Falls back gracefully if mcp-observe is unreachable.
    """
    try:
        raw = await mcp_observe.call_tool("get_system_overview", {})
        if isinstance(raw, list):
            text = next((c.text if hasattr(c, "text") else str(c) for c in raw), str(raw))
            try:
                overview = json.loads(text)
            except Exception:
                overview = {}
        elif isinstance(raw, dict):
            overview = raw
        else:
            overview = {}

        summary  = overview.get("summary", {})
        slo_data = overview.get("slo", {}).get("slos", {})
        errors   = overview.get("error_counts", {}).get("services", [])
        rebal    = overview.get("rebalance", {})

        lines = [
            "## Live System State (fetched right now — use this before calling observation tools)",
            f"Overall SLO status : {summary.get('overall_slo_status', 'unknown')}",
            f"Services up        : {summary.get('services_up', '?')}/5",
            f"Nodes on LB ring   : {summary.get('nodes_on_lb_ring', '?')}",
            f"Nodes in SR        : {summary.get('nodes_in_sr', '?')}",
            f"Ring/SR drift      : {'YES ⚠️' if summary.get('ring_registry_drift') else 'no'}",
            f"SWIM suspicions    : {summary.get('swim_suspicion_count', 0)} "
            f"{'⚠️ nodes may be failing' if summary.get('swim_suspicion_count', 0) > 0 else '(clean)'}",
            f"",
            f"## Deployment Environment",
            f"DEPLOY_MODE        : {runtime.DEPLOY_MODE}",
            f"Azure VM actions   : {'ENABLED' if runtime.AZURE_VM_ACTIONS_ENABLED else 'DISABLED (set AZURE_VM_ACTIONS_ENABLED=true to unlock)'}",
            f"Node stop/restart  : {'Use start_azure_vm / stop_azure_vm tools' if runtime.DEPLOY_MODE == 'azure' and runtime.AZURE_VM_ACTIONS_ENABLED else 'Use restart_container tool (Docker socket)'}",
        ]

        rebal_status = rebal.get("status") if isinstance(rebal, dict) else None
        if rebal_status and rebal_status != "IDLE" and rebal_status != "error":
            lines.append(f"Rebalance status   : {rebal_status} ⚠️")

        lines.append("\nSLO status:")
        for name, data in slo_data.items():
            if not isinstance(data, dict):
                continue
            icon = "✅" if data.get("status") == "OK" else ("❌ BREACH" if data.get("status") == "BREACH" else "⚠️ no_data")
            current = data.get("current")
            current_str = f"{current:.4f}" if isinstance(current, float) else str(current)
            lines.append(
                f"  {icon}  {name}: {current_str} "
                f"(target {data.get('operator','')} {data.get('target','')})"
            )

        noisy = [s for s in errors if isinstance(s, dict) and s.get("error_count", 0) > 0]
        if noisy:
            lines.append(f"\nError counts (last 5 min): {noisy[:4]}")
        else:
            lines.append("\nError counts (last 5 min): none")

        return "\n".join(lines)

    except Exception as exc:
        return (
            "## Live System State\n"
            f"Unavailable — could not reach mcp-observe: {exc}\n"
            "Proceed by calling observation tools directly."
        )


async def _run_agent_loop(
    user_message: str,
    use_act_tools: bool = True,
    event_queue: asyncio.Queue = None,
    source: str = "health_check",
    session_id: str | None = None,
    max_rounds: int | None = None,
    alert_type: Optional[str] = None,
) -> dict:
    """Run the agentic tool-calling loop using the configured LLM provider.

    session_id: if provided, prior conversation turns from this session are
    injected into the message list so the LLM maintains conversational memory.
    alert_type: when provided, narrows the tool list to the per-type allow-list.
    """
    all_tool_calls = []
    proposals = []

    async def emit(event_type: str, data: dict):
        if event_queue:
            await event_queue.put({"type": event_type, **data})

    try:
        await emit("status", {"message": "Connecting to MCP Observe..."})
        async with Client(SSETransport(runtime.ARGS.mcp_observe_url)) as mcp_observe:
            observe_tools = await mcp_observe.list_tools()

            mcp_act = None
            act_tools = []
            if use_act_tools:
                try:
                    await emit("status", {"message": "Connecting to MCP Act..."})
                    mcp_act_client = Client(SSETransport(runtime.ARGS.mcp_act_url))
                    mcp_act = await mcp_act_client.__aenter__()
                    act_tools = await mcp_act.list_tools()
                except Exception:
                    mcp_act = None

            act_tool_names = {t.name for t in act_tools}
            observe_tool_names = {t.name for t in observe_tools}

            tool_defs = _filter_tools_for_source(observe_tools, act_tools, source, alert_type=alert_type)

            await emit("status", {"message": "Fetching live system context..."})
            live_context = await _build_live_context(mcp_observe)

            await emit("status", {"message": "Thinking..."})

            trigger_prefix = TRIGGER_PROMPTS.get(source, TRIGGER_PROMPTS["chat"])
            full_user_message = f"{live_context}\n\n{trigger_prefix}\n\n{user_message}"

            prior_turns: list[dict] = []
            if session_id and session_id in sessions:
                prior_turns = sessions[session_id].get("messages", [])

            messages = [
                {"role": "system", "content": _get_system_prompt()},
                *prior_turns,
                {"role": "user", "content": full_user_message},
            ]

            try:
                rounds = max_rounds if max_rounds is not None else MAX_TOOL_ROUNDS
                for round_num in range(rounds):
                    if round_num >= COMPRESS_AFTER_ROUNDS:
                        messages = _compress_message_history(messages, keep_last_n_rounds=2)

                    try:
                        async with _llm_semaphore:
                            llm_response = await runtime.llm_provider.chat(
                                messages=messages,
                                tools=tool_defs if tool_defs else None,
                                temperature=0.3,
                                max_tokens=4096,
                            )
                    except Exception as api_err:
                        err_msg = f"⚠️ LLM Error: {str(api_err)[:300]}"
                        await emit("done", {"answer": err_msg, "session_id": session_id})
                        return {"answer": err_msg, "tool_calls": all_tool_calls, "proposals": proposals}

                    messages.append(runtime.llm_provider.format_assistant_message(llm_response))

                    if not llm_response.has_tool_calls:
                        answer_text = llm_response.content or ""
                        logger.info(
                            "[loop:answer] source=%s round=%d proposals=%d answer_preview=%.200s",
                            source, round_num, len(proposals), answer_text.replace("\n", " "),
                        )

                        if session_id:
                            _save_session_turn(
                                session_id,
                                user_message,
                                answer_text,
                                [p["id"] for p in proposals],
                            )

                        await emit("done", {"answer": answer_text, "session_id": session_id})
                        return {"answer": answer_text, "tool_calls": all_tool_calls, "proposals": proposals, "session_id": session_id}

                    logger.info(
                        "[loop:tools] source=%s round=%d calling=[%s]",
                        source, round_num, ", ".join(tc.name for tc in llm_response.tool_calls),
                    )
                    for tc in llm_response.tool_calls:
                        fn_name = tc.name
                        fn_args = tc.arguments
                        all_tool_calls.append({"tool": fn_name, "args": fn_args})

                        await emit("tool_call", {"tool": fn_name, "args": fn_args, "round": round_num + 1})

                        try:
                            if fn_name in act_tool_names and mcp_act:
                                result = await mcp_act.call_tool(fn_name, fn_args)
                            elif fn_name in observe_tool_names:
                                result = await mcp_observe.call_tool(fn_name, fn_args)
                            else:
                                result = {"error": f"Unknown tool: {fn_name}"}

                            result_text = json.dumps(result, default=str)[:4000]

                            await emit("tool_result", {"tool": fn_name, "success": '"error"' not in result_text})

                            if fn_name in act_tool_names and not fn_args.get("dry_run", True):
                                logger.warning("[loop:proposal-blocked] tool=%s reason=llm-set-dry_run=False args=%s", fn_name, fn_args)
                            elif fn_name in act_tool_names:
                                if '"error"' in result_text:
                                    logger.warning("[loop:proposal-blocked] tool=%s reason=act-tool-returned-error result=%.200s", fn_name, result_text)
                                else:
                                    # Dedup: reuse existing pending proposal for the same (tool, args)
                                    existing = next(
                                        (p for p in pending_proposals.values()
                                         if p.get("tool") == fn_name and p.get("args") == fn_args
                                         and p.get("status") == "pending"),
                                        None,
                                    )
                                    if existing:
                                        logger.info(
                                            "[loop:proposal-dedup] tool=%s already pending id=%s — skipping duplicate",
                                            fn_name, existing["id"],
                                        )
                                        proposal_id = existing["id"]
                                        if existing not in proposals:
                                            proposals.append(existing)
                                        await emit("proposal", {"id": proposal_id, "tool": fn_name, "args": fn_args})
                                    else:
                                        proposal_id = str(uuid.uuid4())[:8]
                                        proposal = {
                                            "id": proposal_id,
                                            "tool": fn_name,
                                            "args": fn_args,
                                            "result": result,
                                            "created_at": datetime.now(timezone.utc).isoformat(),
                                            "status": "pending",
                                            "source": source,
                                        }
                                        proposals.append(proposal)
                                        pending_proposals[proposal_id] = proposal
                                        await emit("proposal", {"id": proposal_id, "tool": fn_name, "args": fn_args})
                                    # Inject proposal_id into the tool result so the LLM
                                    # cites the correct UUID, not the action description.
                                    try:
                                        result_data = json.loads(result_text)
                                        if isinstance(result_data, dict):
                                            result_data["proposal_id"] = proposal_id
                                            result_text = json.dumps(result_data, default=str)
                                    except Exception:
                                        result_text = f'{{"proposal_id":"{proposal_id}","proposal":{result_text}}}'

                        except Exception as exc:
                            result_text = f"ERROR: {exc}"
                            await emit("tool_result", {"tool": fn_name, "success": False})

                        messages.append(runtime.llm_provider.format_tool_result(tc.id, result_text[:4000]))

            finally:
                if mcp_act:
                    await mcp_act.__aexit__(None, None, None)

    except Exception as conn_err:
        err_msg = f"⚠️ Connection error (is MCP Observe running on {runtime.ARGS.mcp_observe_url}?): {conn_err}"
        await emit("done", {"answer": err_msg, "session_id": session_id})
        return {"answer": err_msg, "tool_calls": all_tool_calls, "proposals": proposals}

    max_rounds_msg = "Reached max tool rounds without final answer."
    await emit("done", {"answer": max_rounds_msg, "session_id": session_id})
    return {"answer": max_rounds_msg, "tool_calls": all_tool_calls, "proposals": proposals}
