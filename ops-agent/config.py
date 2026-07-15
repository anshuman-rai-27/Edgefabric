"""
Centralized configuration — loads tokens and settings from .env file.
All credentials live in .env (or environment variables). No hardcoded secrets.

Usage:
    from config import cfg
    print(cfg.active_provider)
    print(cfg.epam_dial.api_key)
"""

import os
from dataclasses import dataclass, field
from pathlib import Path

# Load .env file if python-dotenv is available
try:
    from dotenv import load_dotenv
    _env_path = Path(__file__).parent / ".env"
    if _env_path.exists():
        load_dotenv(_env_path, override=False)
except ImportError:
    pass  # python-dotenv not installed — rely on real env vars


def _env(key: str, default: str = "") -> str:
    return os.getenv(key, default)


# ─────────────────────────────────────────────────────────────────────────────
# Provider-specific credential blocks
# ─────────────────────────────────────────────────────────────────────────────

@dataclass(frozen=True)
class EPAMDialConfig:
    api_key: str = ""
    model: str = "gpt-5.2-2025-12-11"   # GPT-5.2 standard (reliable default on EPAM DIAL)
    base_url: str = "https://ai-proxy.lab.epam.com"
    api_version: str = "2023-08-01-preview"


@dataclass(frozen=True)
class GroqConfig:
    api_key: str = ""
    model: str = "llama-3.3-70b-versatile"
    fallback_model: str = "llama-3.1-8b-instant"


@dataclass(frozen=True)
class OpenAIConfig:
    api_key: str = ""
    model: str = "gpt-4o"


@dataclass(frozen=True)
class GeminiConfig:
    api_key: str = ""
    model: str = "gemini-2.0-flash"


# ─────────────────────────────────────────────────────────────────────────────
# Top-level config
# ─────────────────────────────────────────────────────────────────────────────

@dataclass(frozen=True)
class AppConfig:
    """Single source of truth for all ops-agent configuration."""

    # Active provider name
    active_provider: str = ""

    # Provider configs
    epam_dial: EPAMDialConfig = field(default_factory=EPAMDialConfig)
    groq: GroqConfig = field(default_factory=GroqConfig)
    openai: OpenAIConfig = field(default_factory=OpenAIConfig)
    gemini: GeminiConfig = field(default_factory=GeminiConfig)

    # MCP URLs
    mcp_observe_url: str = "http://localhost:8200/sse"
    mcp_act_url: str = "http://localhost:8300/sse"

    # Agent settings
    ops_agent_port: int = 8100
    monitor_interval_min: int = 10

    def provider_kwargs(self, provider_name: str | None = None) -> dict:
        """Return the kwargs dict for create_provider() for the given provider."""
        name = (provider_name or self.active_provider).lower().strip()
        if name in ("epam-dial", "epam_dial", "dial"):
            return {
                "api_key": self.epam_dial.api_key,
                "model": self.epam_dial.model,
                "base_url": self.epam_dial.base_url,
                "api_version": self.epam_dial.api_version,
            }
        if name == "groq":
            return {
                "api_key": self.groq.api_key,
                "model": self.groq.model,
                "fallback_model": self.groq.fallback_model,
            }
        if name == "openai":
            return {"api_key": self.openai.api_key, "model": self.openai.model}
        if name == "gemini":
            return {"api_key": self.gemini.api_key, "model": self.gemini.model}
        return {}


def load_config() -> AppConfig:
    """Build AppConfig from environment variables (and .env file)."""
    return AppConfig(
        active_provider=_env("LLM_PROVIDER", "epam-dial"),
        epam_dial=EPAMDialConfig(
            # Prefer EPAM_DIAL_API_KEY (provider-specific, set in .env).
            # Fall back to LLM_API_KEY (generic override used in docker-compose).
            # Empty string = no key — will cause 401 on first call.
            api_key=_env("EPAM_DIAL_API_KEY") or _env("LLM_API_KEY", ""),
            model=_env("EPAM_DIAL_MODEL", _env("LLM_MODEL", "gpt-5.2-2025-12-11")),
            base_url=_env("EPAM_DIAL_BASE_URL", "https://ai-proxy.lab.epam.com"),
            api_version=_env("EPAM_DIAL_API_VERSION", "2023-08-01-preview"),
        ),
        groq=GroqConfig(
            api_key=_env("GROQ_API_KEY"),
            model=_env("GROQ_MODEL", "llama-3.3-70b-versatile"),
            fallback_model=_env("GROQ_FALLBACK_MODEL", "llama-3.1-8b-instant"),
        ),
        openai=OpenAIConfig(
            api_key=_env("OPENAI_API_KEY"),
            model=_env("OPENAI_MODEL", "gpt-4o"),
        ),
        gemini=GeminiConfig(
            api_key=_env("GEMINI_API_KEY"),
            model=_env("GEMINI_MODEL", "gemini-2.0-flash"),
        ),
        mcp_observe_url=_env("MCP_OBSERVE_URL", "http://localhost:8200/sse"),
        mcp_act_url=_env("MCP_ACT_URL", "http://localhost:8300/sse"),
        ops_agent_port=int(_env("OPS_AGENT_PORT", "8100")),
        monitor_interval_min=int(_env("MONITOR_INTERVAL_MIN", "10")),
    )


# Module-level singleton — import this everywhere
cfg: AppConfig = load_config()

