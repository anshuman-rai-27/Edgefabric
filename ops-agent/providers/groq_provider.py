"""
Groq LLM provider implementation.
"""

import json
from groq import AsyncGroq
from .base import LLMProvider, LLMResponse, ToolCall, ToolDefinition


def _sanitize_schema(schema: dict) -> dict:
    """Strip unsupported keys and minimize schema for Groq."""
    if not isinstance(schema, dict):
        return {"type": "object", "properties": {}}
    REMOVE = {"$schema", "$id", "definitions", "$defs", "additionalProperties",
              "title", "description", "examples", "default"}
    clean = {k: v for k, v in schema.items() if k not in REMOVE}
    if "properties" in clean and isinstance(clean["properties"], dict):
        clean["properties"] = {k: _sanitize_schema(v) for k, v in clean["properties"].items()}
    clean.pop("description", None)
    clean.setdefault("type", "object")
    clean.setdefault("properties", {})
    return clean


class GroqProvider(LLMProvider):
    """Groq cloud LLM provider (Llama, Mixtral, etc.)."""

    def __init__(self, api_key: str, model: str = "llama-3.3-70b-versatile",
                 fallback_model: str = "llama-3.1-8b-instant"):
        self._client = AsyncGroq(api_key=api_key)
        self._model = model
        self._fallback_model = fallback_model

    @property
    def model_name(self) -> str:
        return self._model

    def _convert_tools(self, tools: list[ToolDefinition] | None) -> list[dict] | None:
        if not tools:
            return None
        return [
            {
                "type": "function",
                "function": {
                    "name": t.name,
                    "description": t.description[:200],
                    "parameters": _sanitize_schema(t.parameters),
                },
            }
            for t in tools[:15]
        ]

    async def chat(
        self,
        messages: list[dict],
        tools: list[ToolDefinition] | None = None,
        temperature: float = 0.3,
        max_tokens: int = 4096,
    ) -> LLMResponse:
        groq_tools = self._convert_tools(tools)
        try:
            response = await self._client.chat.completions.create(
                model=self._model,
                messages=messages,
                tools=groq_tools,
                tool_choice="auto" if groq_tools else None,
                temperature=temperature,
                max_tokens=max_tokens,
            )
        except Exception as e:
            err = str(e)
            if "413" in err or "rate_limit" in err or "too large" in err.lower():
                response = await self._client.chat.completions.create(
                    model=self._fallback_model,
                    messages=messages,
                    temperature=temperature,
                    max_tokens=min(max_tokens, 2048),
                )
            else:
                raise

        msg = response.choices[0].message
        tool_calls = []
        if msg.tool_calls:
            for tc in msg.tool_calls:
                tool_calls.append(ToolCall(
                    id=tc.id,
                    name=tc.function.name,
                    arguments=json.loads(tc.function.arguments or "{}"),
                ))

        return LLMResponse(
            content=msg.content,
            tool_calls=tool_calls,
            finish_reason=response.choices[0].finish_reason or "stop",
        )

    def format_tool_result(self, tool_call_id: str, content: str) -> dict:
        return {"role": "tool", "tool_call_id": tool_call_id, "content": content}

    def format_assistant_message(self, response: LLMResponse) -> dict:
        """Re-create the raw Groq message for conversation history."""
        msg: dict = {"role": "assistant", "content": response.content}
        if response.tool_calls:
            msg["tool_calls"] = [
                {
                    "id": tc.id,
                    "type": "function",
                    "function": {"name": tc.name, "arguments": json.dumps(tc.arguments)},
                }
                for tc in response.tool_calls
            ]
        return msg

