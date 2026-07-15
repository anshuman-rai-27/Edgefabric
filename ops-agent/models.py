"""Domain dataclasses and API request models."""

from dataclasses import dataclass
from pydantic import BaseModel


@dataclass
class HealthSnapshot:
    slo_pass: bool
    swim_suspicions: int
    drift: bool
    total_errors: int
    rebalance_active: bool


@dataclass
class TriggerEvent:
    rule_name: str
    alert_type: str
    severity: str
    message: str
    snapshot_values: dict


class QueryRequest(BaseModel):
    message: str
    session_id: str | None = None


class AlertRequest(BaseModel):
    alerts: list[dict] = []
    status: str = ""
    commonLabels: dict = {}


class ModelSwitch(BaseModel):
    model_id: str
