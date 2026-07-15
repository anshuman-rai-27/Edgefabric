"""
EPAM Dial LLM provider — OpenAI-compatible API via Azure-style endpoint.
Endpoint: https://ai-proxy.lab.epam.com/openai/deployments/{model}/chat/completions

Model families handled:
  • standard        — temperature + max_tokens (GPT-4o, Claude, Gemini, Llama, …)
  • reasoning       — no temperature, max_completion_tokens  (o-series, -reasoning suffix,
                       select gpt-5.x variants)
  • claude_thinking — Claude extended-thinking variants requiring thinking.budget_tokens
                       and a larger max_tokens window

All three families are auto-detected from the model ID and the payload is adjusted
accordingly. On unexpected 400 errors the provider retries with corrected params up to
2 times, which handles any new models whose requirements we haven't yet catalogued.
"""

import asyncio
import json
import logging
import uuid
import httpx
from .base import LLMProvider, LLMResponse, ToolCall, ToolDefinition

logger = logging.getLogger(__name__)


_DEFAULT_BASE = "https://ai-proxy.lab.epam.com"
_API_VERSION = "2023-08-01-preview"

# ── Model IDs that are non-text (image gen, TTS, audio) — exclude from chat dropdown ──
_NON_TEXT_PREFIXES = ("tts-", "whisper-", "gpt-image-")
_NON_TEXT_SUBSTRINGS = ("-transcribe", "-diarize", "stable-image", "stability.")
_NON_TEXT_EXACT = frozenset()

# ── Bedrock Claude with-thinking: EPAM Dial rejects the `thinking` parameter
# ("Extra inputs are not permitted") AND has an undiscoverable default budget
# that makes standard max_tokens too small. These models are effectively
# unusable via this endpoint — exclude them from the dropdown entirely.
# Note: VertexAI thinking models (e.g. gemini-3.1-pro-preview-with-thinking,
# claude-sonnet-4@20250514) work fine via standard params and are NOT excluded.
def _is_unsupported_model(model_id: str) -> bool:
    m = model_id.lower()
    return m.startswith("anthropic.claude") and m.endswith("-with-thinking")


def _is_non_text_model(model_id: str) -> bool:
    """Return True for image-gen, TTS, and transcription models."""
    m = model_id.lower()
    if any(m.startswith(p) for p in _NON_TEXT_PREFIXES):
        return True
    if any(s in m for s in _NON_TEXT_SUBSTRINGS):
        return True
    return model_id in _NON_TEXT_EXACT


def _model_family(model_id: str) -> str:
    """
    Return the model family string used to select the correct API payload shape.

    'standard'  → temperature + max_tokens  (default, covers GPT-4o, Claude, Gemini, Llama…)
    'reasoning' → no temperature, max_completion_tokens instead of max_tokens

    NOTE: 'claude_thinking' was removed — Bedrock Claude -with-thinking models are
    excluded from the dropdown (EPAM Dial rejects the thinking parameter for them).
    VertexAI thinking models (gemini-3.1-pro-preview-with-thinking) use standard params.
    """
    m = model_id.lower()

    # OpenAI o-series (o1, o3, o4) — no temperature, max_completion_tokens
    if any(m.startswith(p) for p in ("o1-", "o3-", "o3 ", "o4-")):
        return "reasoning"

    # Explicit -reasoning suffix (present on many GPT-5.x variants)
    if m.endswith("-reasoning"):
        return "reasoning"

    # Specific GPT-5 base / nano / mini models that use max_completion_tokens
    _reasoning_exact = {
        "gpt-5-2025-08-07",
        "gpt-5-mini-2025-08-07",
        "gpt-5-nano-2025-08-07",
        "gpt-5.5-2026-04-24",
        # anthropic.claude-opus-4-7: `temperature` is deprecated for this model
        "anthropic.claude-opus-4-7",
    }
    if model_id in _reasoning_exact:
        return "reasoning"

    # GPT-5.x *-chat-* and *-codex-* variants that reject temperature
    # (e.g. gpt-5.2-chat-2025-12-11, gpt-5.1-codex-2025-11-13)
    # Note: gpt-5-chat-2025-08-07 is fine with temperature — it's the "standard" chat model.
    if m.startswith("gpt-5") and m != "gpt-5-chat-2025-08-07":
        if "-chat-" in m or "-codex-" in m:
            return "reasoning"

    return "standard"


class EPAMDialProvider(LLMProvider):
    """EPAM AI Dial provider (OpenAI-compatible, Azure-style auth)."""

    def __init__(
        self,
        api_key: str,
        model: str = "gpt-5.2-2025-12-11",
        base_url: str = _DEFAULT_BASE,
        api_version: str = _API_VERSION,
    ):
        self._api_key = api_key
        self._model = model
        self._base_url = base_url.rstrip("/")
        self._api_version = api_version
        self._client = httpx.AsyncClient(timeout=120, verify=False)

        _m = model.lower()
        # Claude models (standard) require temperature=1.0
        self._is_claude = _m.startswith("claude") or _m.startswith("anthropic.claude")
        self._family = _model_family(model)

    @property
    def model_name(self) -> str:
        return f"epam-dial/{self._model}"

    def _endpoint(self) -> str:
        return (
            f"{self._base_url}/openai/deployments/{self._model}"
            f"/chat/completions?api-version={self._api_version}"
        )

    def _convert_tools(self, tools: list[ToolDefinition] | None) -> list[dict] | None:
        if not tools:
            return None
        return [
            {
                "type": "function",
                "function": {
                    "name": t.name,
                    "description": t.description[:300],
                    "parameters": t.parameters,
                },
            }
            for t in tools[:64]
        ]

    def _build_payload(
        self,
        messages: list[dict],
        tools: list[ToolDefinition] | None,
        temperature: float,
        max_tokens: int,
    ) -> dict:
        """Build the initial request payload based on the detected model family."""
        family = self._family

        if family == "reasoning":
            # Reasoning models (o-series, -reasoning suffix, select gpt-5.x,
            # and models where temperature is deprecated):
            #   • do NOT accept temperature
            #   • use max_completion_tokens instead of max_tokens
            payload: dict = {
                "max_completion_tokens": max_tokens,
                "messages": messages,
            }

        else:
            # Standard: temperature + max_tokens
            # Claude (all variants except reasoning) require temperature=1.0
            effective_temp = 1.0 if self._is_claude else temperature
            payload = {
                "temperature": effective_temp,
                "max_tokens": max_tokens,
                "messages": messages,
            }

        converted_tools = self._convert_tools(tools)
        if converted_tools:
            payload["tools"] = converted_tools
            payload["tool_choice"] = "auto"

        return payload

    async def chat(
        self,
        messages: list[dict],
        tools: list[ToolDefinition] | None = None,
        temperature: float = 0.3,
        max_tokens: int = 4096,
    ) -> LLMResponse:
        headers = {
            "Api-Key": self._api_key,
            "Content-Type": "application/json",
        }
        payload = self._build_payload(messages, tools, temperature, max_tokens)

        # ── Retry loop: auto-heal 429 rate-limits and unexpected 400s ────────────
        for attempt in range(4):
            try:
                resp = await self._client.post(self._endpoint(), headers=headers, json=payload)
                if resp.status_code == 429 and attempt < 3:
                    retry_after = resp.headers.get("Retry-After")
                    wait = int(retry_after) if retry_after and retry_after.isdigit() else (10 * (3 ** attempt))
                    wait = min(wait, 60)  # cap — EPAM DIAL Retry-After can be 3600
                    logger.warning("EPAM DIAL 429 on attempt %d — retrying in %ds", attempt, wait)
                    await asyncio.sleep(wait)
                    continue
                resp.raise_for_status()
                break   # success — fall through to response parsing
            except httpx.HTTPStatusError as exc:
                if exc.response.status_code != 400 or attempt >= 2:
                    raise
                try:
                    err_msg = exc.response.json().get("error", {}).get("message", "")
                except Exception:
                    raise

                if ("temperature" in err_msg and "not supported" in err_msg) or \
                   ("temperature" in err_msg and "deprecated" in err_msg):
                    # Model rejects temperature entirely (not supported / deprecated)
                    payload.pop("temperature", None)
                elif "max_tokens" in err_msg and "not supported" in err_msg:
                    # Model needs max_completion_tokens instead of max_tokens
                    payload["max_completion_tokens"] = payload.pop("max_tokens")
                else:
                    raise   # unknown 400 — bubble up with original message

        data = resp.json()
        choice = data["choices"][0]
        msg = choice["message"]

        # Claude with thinking returns content as a list of content blocks:
        # [{"type": "thinking", "thinking": "..."}, {"type": "text", "text": "..."}]
        # Extract all "text" blocks; skip internal "thinking" blocks.
        raw_content = msg.get("content")
        if isinstance(raw_content, list):
            text_parts = [
                block.get("text", "")
                for block in raw_content
                if isinstance(block, dict) and block.get("type") == "text"
            ]
            content = "\n".join(text_parts).strip() or None
        else:
            content = raw_content  # plain string (GPT-style response)

        tool_calls = []
        if msg.get("tool_calls"):
            for tc in msg["tool_calls"]:
                tool_calls.append(ToolCall(
                    id=tc.get("id") or f"call_{uuid.uuid4().hex[:8]}",
                    name=tc["function"]["name"],
                    arguments=json.loads(tc["function"].get("arguments") or "{}"),
                ))

        return LLMResponse(
            content=content,
            tool_calls=tool_calls,
            finish_reason=choice.get("finish_reason", "stop"),
        )

    async def list_models(self) -> list[dict]:
        """Fetch chat models from EPAM Dial, filtered and labelled for the UI dropdown.

        Filtering:
          • Only chat_completion=True models
          • Non-text models (image gen, TTS, audio transcription) are excluded
          • Duplicate display_names get a distinguishing type suffix appended

        The returned 'label' field is always unique and human-readable — use this
        in the UI <option> text, not display_name.
        """
        url = f"{self._base_url}/openai/models?api-version={self._api_version}"
        headers = {"Api-Key": self._api_key}
        resp = await self._client.get(url, headers=headers)
        resp.raise_for_status()
        raw_models = resp.json().get("data", [])

        # ── Step 1: keep only usable text-chat models ────────────────────────
        chat_models = [
            m for m in raw_models
            if m.get("capabilities", {}).get("chat_completion", False)
            and not _is_non_text_model(m["id"])
            and not _is_unsupported_model(m["id"])   # excludes broken -with-thinking Bedrock models
        ]

        # ── Step 2: determine model family / type label ───────────────────────
        _type_suffix = {
            "reasoning": " ⚡ Reasoning",
            "standard":  "",
        }

        result = []
        for m in chat_models:
            mid = m["id"]
            fam = _model_family(mid)
            display = m.get("display_name") or mid
            result.append({
                "id": mid,
                "display_name": display,
                "model_type": fam,
                "type_label": _type_suffix.get(fam, ""),
                "description": (m.get("description") or "")[:200],
                "capabilities": {
                    "chat": True,
                    "tools": m.get("features", {}).get("tools", False),
                },
                "lifecycle_status": m.get("lifecycle_status", "unknown"),
            })

        # ── Step 3: deduplicate display_names by appending type_label ────────
        # Count how many models share each display_name
        from collections import Counter
        name_counts = Counter(r["display_name"] for r in result)
        for r in result:
            suffix = r["type_label"]
            if name_counts[r["display_name"]] > 1 and suffix:
                # Append the type suffix to distinguish (e.g. "Claude Sonnet 4.6 🧠 Thinking")
                r["label"] = r["display_name"] + suffix
            else:
                r["label"] = r["display_name"]

        # Final dedup pass: if label is still not unique, append short ID tail
        label_counts = Counter(r["label"] for r in result)
        for r in result:
            if label_counts[r["label"]] > 1:
                # Append last segment of model ID as disambiguation
                tail = r["id"].split(".")[-1][:20]
                r["label"] = f"{r['label']} [{tail}]"

        return result

    def format_tool_result(self, tool_call_id: str, content: str) -> dict:
        return {"role": "tool", "tool_call_id": tool_call_id, "content": content}

    def format_assistant_message(self, response: LLMResponse) -> dict:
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

