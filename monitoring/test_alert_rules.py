"""
TDD pre-coding test for monitoring/prometheus-alerts.yml alert rules.
Task: task-020 | AC-18 | EPMICMPAT-235

Validates that:
  - Total alert count == 16 (7 existing + 9 new)
  - All 9 new alert names are present
  - Each new alert has an 'alert_type' key in its labels block
  - All 7 existing alert names are still present (backward compatibility)

Run with: python monitoring/test_alert_rules.py
Exit 0 on success, exit 1 on any failure.
"""

import sys
import os

try:
    import yaml
except ImportError:
    print("FAIL: PyYAML not installed. Run: pip install pyyaml")
    sys.exit(1)

# ---------------------------------------------------------------------------
# Configuration
# ---------------------------------------------------------------------------

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
ALERTS_FILE = os.path.join(SCRIPT_DIR, "prometheus-alerts.yml")

EXISTING_ALERT_NAMES = [
    "SLO_AvailabilityFastBurn",
    "SLO_AvailabilitySlowBurn",
    "SLO_ReadLatencyFastBurn",
    "SLO_ReadLatencySlowBurn",
    "SLO_WriteLatencyFastBurn",
    "SLO_WriteLatencySlowBurn",
    "SLO_CacheHitRateLow",
]

NEW_ALERT_NAMES = [
    "CacheCapacityWarning",
    "CacheCapacityCritical",
    "CacheEvictionSpike",
    "TTLSweepStall",
    "CacheHitRateDegradation",
    "SwimSuspicionDetected",
    "NodeDeadConfirmed",
    "LBSRDriftDetected",
    "JVMHeapPressure",
]

EXPECTED_TOTAL = len(EXISTING_ALERT_NAMES) + len(NEW_ALERT_NAMES)  # 16

# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------

def load_yaml(path):
    with open(path, "r") as fh:
        return yaml.safe_load(fh)


def collect_alerts(data):
    """Return a flat dict of {alert_name: rule_dict} across all groups."""
    alerts = {}
    for group in data.get("groups", []):
        for rule in group.get("rules", []):
            name = rule.get("alert")
            if name:
                alerts[name] = rule
    return alerts


def run_assertions(alerts):
    failures = []

    # ------------------------------------------------------------------
    # 1. Total alert count
    # ------------------------------------------------------------------
    actual_total = len(alerts)
    if actual_total != EXPECTED_TOTAL:
        failures.append(
            f"FAIL [total count]: expected {EXPECTED_TOTAL} alerts, "
            f"got {actual_total}. "
            f"Present: {sorted(alerts.keys())}"
        )

    # ------------------------------------------------------------------
    # 2. All 7 existing alerts present (backward compatibility)
    # ------------------------------------------------------------------
    for name in EXISTING_ALERT_NAMES:
        if name not in alerts:
            failures.append(
                f"FAIL [existing alert missing]: '{name}' not found in rules"
            )

    # ------------------------------------------------------------------
    # 3. All 9 new alerts present
    # ------------------------------------------------------------------
    for name in NEW_ALERT_NAMES:
        if name not in alerts:
            failures.append(
                f"FAIL [new alert missing]: '{name}' not found in rules"
            )

    # ------------------------------------------------------------------
    # 4. Each new alert has 'alert_type' in its labels block
    # ------------------------------------------------------------------
    for name in NEW_ALERT_NAMES:
        if name not in alerts:
            continue  # already flagged above
        rule = alerts[name]
        labels = rule.get("labels") or {}
        if "alert_type" not in labels:
            failures.append(
                f"FAIL [alert_type label missing]: alert '{name}' "
                f"has labels {labels} but no 'alert_type' key"
            )

    return failures


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------

def main():
    # Load file
    if not os.path.exists(ALERTS_FILE):
        print(f"FAIL: File not found: {ALERTS_FILE}")
        sys.exit(1)

    data = load_yaml(ALERTS_FILE)
    alerts = collect_alerts(data)

    print(f"INFO: Loaded {ALERTS_FILE}")
    print(f"INFO: Found {len(alerts)} alert rule(s): {sorted(alerts.keys())}")

    failures = run_assertions(alerts)

    if failures:
        print(f"\n{'='*60}")
        print(f"RESULT: FAILED — {len(failures)} assertion(s) failed")
        print(f"{'='*60}")
        for msg in failures:
            print(f"  {msg}")
        sys.exit(1)
    else:
        print(f"\n{'='*60}")
        print("RESULT: PASSED — all assertions satisfied")
        print(f"{'='*60}")
        sys.exit(0)


if __name__ == "__main__":
    main()
