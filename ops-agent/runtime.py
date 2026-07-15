"""Runtime singletons: parsed CLI args, env flags, and LLM provider instance.

All other modules import ARGS, DEPLOY_MODE, AZURE_VM_ACTIONS_ENABLED, and
llm_provider from here instead of from agent.py, breaking the circular-import
that would arise if loop.py or health.py imported the top-level agent module.

switch_model() in agent.py reassigns `llm_provider` on this module directly:
    import runtime; runtime.llm_provider = create_provider(...)
"""

import argparse
import os

from config import cfg
from providers import create_provider, LLMProvider


def _parse_args() -> argparse.Namespace:
    p = argparse.ArgumentParser(description="EdgeFabric Ops Agent")
    p.add_argument("--llm-provider", default=cfg.active_provider)
    p.add_argument("--llm-api-key", default=None)
    p.add_argument("--llm-model", default=os.getenv("LLM_MODEL", ""))
    p.add_argument("--mcp-observe-url", default=cfg.mcp_observe_url)
    p.add_argument("--mcp-act-url", default=cfg.mcp_act_url)
    p.add_argument("--monitor-interval", type=int, default=cfg.monitor_interval_min)
    p.add_argument("--port", type=int, default=cfg.ops_agent_port)
    return p.parse_args()


ARGS = _parse_args()

DEPLOY_MODE: str = os.getenv("DEPLOY_MODE", "local").lower().strip()
AZURE_VM_ACTIONS_ENABLED: bool = os.getenv("AZURE_VM_ACTIONS_ENABLED", "false").lower() == "true"

_provider_kwargs = cfg.provider_kwargs(ARGS.llm_provider)
if ARGS.llm_api_key:
    _provider_kwargs["api_key"] = ARGS.llm_api_key
if ARGS.llm_model:
    _provider_kwargs["model"] = ARGS.llm_model

llm_provider: LLMProvider = create_provider(ARGS.llm_provider, **_provider_kwargs)
