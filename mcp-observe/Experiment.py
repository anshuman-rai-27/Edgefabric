"""
Minimal Groq Agent — EdgeFabric MCP Observe
============================================
Connects to the MCP Observe server (SSE on :8200) and lets
Groq drive which observation tools to call.

Usage:
    # 1. Start MCP observe server first:
    #    python server.py

    # 2. Run this agent:
    #    python Experiment.py
    #    python Experiment.py "What is the current SLO status?"
"""

import asyncio
import json
import sys

from groq import Groq
from fastmcp import Client
from fastmcp.client.transports import SSETransport

# ── Config ────────────────────────────────────────────────────────────────────
GROQ_API_KEY  = "groqKey"   # https://console.groq.com → API Keys
MCP_SERVER_URL = "http://localhost:8200/sse"
MODEL          = "llama-3.3-70b-versatile"  # fast + capable; swap freely
MAX_TOOL_ROUNDS = 5                          # safety cap on tool-call loops

# ── Helpers ───────────────────────────────────────────────────────────────────

def _sanitize_schema(schema: dict) -> dict:
    """
    Strip JSON-schema keywords that Groq rejects (e.g. $schema, definitions,
    additionalProperties) and ensure the top-level type is 'object'.
    """
    if not isinstance(schema, dict):
        return {"type": "object", "properties": {}}

    REMOVE_KEYS = {"$schema", "$id", "definitions", "$defs", "additionalProperties"}
    clean = {k: v for k, v in schema.items() if k not in REMOVE_KEYS}

    # Recursively clean nested property schemas
    if "properties" in clean and isinstance(clean["properties"], dict):
        clean["properties"] = {
            k: _sanitize_schema(v) for k, v in clean["properties"].items()
        }

    # Groq requires top-level type=object
    clean.setdefault("type", "object")
    clean.setdefault("properties", {})
    return clean


def mcp_tools_to_groq_schema(tools) -> list[dict]:
    """Convert FastMCP tool objects → Groq function-calling schema."""
    groq_tools = []
    for t in tools:
        groq_tools.append({
            "type": "function",
            "function": {
                "name": t.name,
                "description": t.description or "",
                "parameters": _sanitize_schema(t.inputSchema if t.inputSchema else {}),
            },
        })
    return groq_tools


async def run_agent(user_query: str) -> None:
    client_groq = Groq(api_key=GROQ_API_KEY)

    print(f"\n🤖  Query : {user_query}")
    print("─" * 60)

    async with Client(SSETransport(MCP_SERVER_URL)) as mcp:
        # Fetch available tools from the MCP server
        tools = await mcp.list_tools()
        groq_schema = mcp_tools_to_groq_schema(tools)

        messages = [
            {
                "role": "system",
                "content": (
                    "You are an EdgeFabric Atlas observability agent. "
                    "Use the provided tools to answer questions about the system. "
                    "Be concise."
                ),
            },
            {"role": "user", "content": user_query},
        ]

        # Agentic loop — Groq decides when it has enough info
        for round_num in range(MAX_TOOL_ROUNDS):
            try:
                response = client_groq.chat.completions.create(
                    model=MODEL,
                    messages=messages,
                    tools=groq_schema,
                    tool_choice="auto",
                )
            except Exception as e:
                print(f"\n❌  Groq API error: {e}")
                return

            msg = response.choices[0].message
            messages.append(msg)  # keep history

            # No tool calls → final answer
            if not msg.tool_calls:
                print(f"\n✅  Answer:\n{msg.content}")
                return

            # Execute each requested tool via MCP
            for tc in msg.tool_calls:
                fn_name = tc.function.name
                fn_args = json.loads(tc.function.arguments or "{}")

                print(f"  🔧  [{round_num+1}] Calling tool: {fn_name}({fn_args})")
                try:
                    result = await mcp.call_tool(fn_name, fn_args)
                    result_text = json.dumps(result, default=str)
                except Exception as exc:
                    result_text = f"ERROR: {exc}"

                messages.append({
                    "role": "tool",
                    "tool_call_id": tc.id,
                    "content": result_text,
                })

        print("\n⚠️  Reached max tool rounds.")


# ── Entry point ───────────────────────────────────────────────────────────────
if __name__ == "__main__":
    query = " ".join(sys.argv[1:]) if len(sys.argv) > 1 else "Give me a system overview of EdgeFabric."
    asyncio.run(run_agent(query))
