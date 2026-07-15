"""
Provider factory — instantiate the right LLM provider from config.
Add new providers here as they become available.
"""

from .base import LLMProvider


def create_provider(provider_name: str, **kwargs) -> LLMProvider:
    """
    Create an LLM provider by name.

    Supported providers:
      - "groq"   : GroqProvider(api_key, model, fallback_model)
      - "gemini" : (future) GeminiProvider(api_key, model)
      - "openai" : (future) OpenAIProvider(api_key, model)

    Example:
        provider = create_provider("groq", api_key="gsk_...", model="llama-3.3-70b-versatile")
    """
    name = provider_name.lower().strip()

    if name == "groq":
        from .groq_provider import GroqProvider
        return GroqProvider(
            api_key=kwargs["api_key"],
            model=kwargs.get("model", "llama-3.3-70b-versatile"),
            fallback_model=kwargs.get("fallback_model", "llama-3.1-8b-instant"),
        )

    if name in ("epam-dial", "epam_dial", "dial"):
        from .epam_dial_provider import EPAMDialProvider
        return EPAMDialProvider(
            api_key=kwargs["api_key"],
            model=kwargs.get("model", "gpt-4o"),
            base_url=kwargs.get("base_url", "https://ai-proxy.lab.epam.com"),
            api_version=kwargs.get("api_version", "2023-08-01-preview"),
        )

    # ── Future providers ──
    # if name == "gemini":
    #     from .gemini_provider import GeminiProvider
    #     return GeminiProvider(api_key=kwargs["api_key"], model=kwargs.get("model", "gemini-2.0-flash"))
    #
    # if name == "openai":
    #     from .openai_provider import OpenAIProvider
    #     return OpenAIProvider(api_key=kwargs["api_key"], model=kwargs.get("model", "gpt-4o"))

    raise ValueError(
        f"Unknown LLM provider: '{provider_name}'. "
        f"Supported: epam-dial, groq. Set LLM_PROVIDER env var or --llm-provider arg."
    )

