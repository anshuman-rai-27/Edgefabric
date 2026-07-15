"""Prompt content for the ops-agent LLM context architecture.

Layer 1: load_system_prompt() — permanent architecture knowledge and rules.
Layer 3: TRIGGER_PROMPTS — per-mode instruction prefixes.
Layer 2 (live context) is built dynamically in loop._build_live_context().
"""

from pathlib import Path


def load_system_prompt() -> str:
    return (Path(__file__).parent / "system.md").read_text(encoding="utf-8")


TRIGGER_PROMPTS: dict[str, str] = {
    "health_check": (
        "TASK: Routine health check.\n"
        "The live system context above is your primary data source. "
        "Only call additional tools if the context shows a breach, suspicion timers > 0, "
        "error counts > 0, or drift detected. "
        "If everything looks healthy, confirm it briefly without extra tool calls. "
        "Produce a health digest in the format specified in your instructions."
    ),
    "alert": (
        "TASK: Priority alert investigation.\n"
        "A Prometheus alert has fired — this is NOT a routine check.\n"
        "REQUIRED PROCEDURE — follow these steps in order:\n"
        "  1. CALL at least one OBSERVE tool specific to this alert type. "
        "The live context is orientation only — tool results are the formal evidence. "
        "Do NOT write your analysis before calling tools.\n"
        "  2. Identify the root cause from tool results.\n"
        "  3. CALL at least one ACT tool with dry_run=True to create a proposal. "
        "A text-only response with no ACT tool call is incomplete for any active, persistent failure.\n"
        "SWIM-specific rule: for NodeDeadConfirmed or SwimSuspicionDetected, "
        "after calling get_swim_health() you MUST propose force_swim_rejoin (try first) "
        "or restart_container. A dead node always requires a proposal.\n"
        "Rank proposals by risk: force_swim_rejoin → restart_container → drain_node."
    ),
    "chat": (
        "TASK: Answer the operator's question.\n"
        "Use the live context above as your starting point. "
        "Call additional tools only if the question requires data not already in the context. "
        "Answer concisely in plain English.\n\n"
        "AFFIRMATIVE SHORTCUT — check this first, before anything else:\n"
        "If the operator's message is a short affirmative ('yes', 'ok', 'proceed', 'do it', "
        "'create', 'create proposal', 'go ahead', 'confirm', 'sure', 'please', 'make it', "
        "'yes please', 'approved', or similar) AND the conversation history contains a "
        "recommended action that has NOT yet been executed as a proposal:\n"
        "→ IMMEDIATELY call that ACT tool with dry_run=True.\n"
        "→ Show the proposal confirmation and STOP.\n"
        "→ Do NOT describe the action, do NOT ask 'Would you like me to proceed?',\n"
        "   do NOT repeat the recommendation. Just. Call. The. Tool.\n\n"
        "For all other messages: propose ACT tools with dry_run=True if the operator "
        "describes a problem that needs fixing."
    ),
    "verification": (
        "TASK: Post-action verification (observe only — do NOT propose new actions).\n"
        "An action was just executed. Verify whether it resolved the issue "
        "by checking the current system state. "
        "Report: RESOLVED / PARTIAL / NOT_RESOLVED with specific evidence. "
        "Do NOT call any ACT tools during verification. "
        "IMPORTANT: You cannot create proposals in verification mode. "
        "If NOT_RESOLVED or PARTIAL: state the single best next action in one line, then end with:\n"
        "'➡️ Type exactly: <specific natural language command for the operator to send>'\n"
        "Examples: '➡️ Type exactly: restart cache-node-1'\n"
        "          '➡️ Type exactly: force rejoin node-1'\n"
        "          '➡️ Type exactly: deregister dead node-2'\n"
        "The command must be specific enough that the next agent turn can immediately call "
        "the right ACT tool without any further confirmation. "
        "Do NOT ask 'Would you like me to proceed?' — you are read-only."
    ),
}
