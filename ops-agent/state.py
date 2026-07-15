"""Shared mutable runtime state — imported by loop, proposals, health, and agent.

These are module-level singletons intentionally. No business logic here.
"""

health_reports: list[dict] = []
pending_proposals: dict[str, dict] = {}
action_history: list[dict] = []
query_history: list[dict] = []
