"""Checker for the mutation controller validation fixtures (standard library only).

    python tool/mutation/validation/check.py <subcommand> ...

Exit codes: 0 pass, 1 a checked value failed, 2 setup or input error
(malformed or unreadable manifest, catalogue or descriptor).
"""
import json
import sys

ADAPTERS = ("dart_mutant", "pit-gradle", "pit-maven", "stryker-net")
TOGGLES = ("broken", "flaky")
SCENARIO_KEYS = {"id", "enabled", "workspace", "target", "overlay", "ignore",
                 "toggles", "steps", "flags", "expect"}


class ManifestError(Exception):
    """A manifest, catalogue or descriptor that cannot be used (exit 2)."""


class Manifest:
    def __init__(self, adapter, scenarios):
        self.adapter = adapter
        self.scenarios = scenarios

    def select(self, scenario_id):
        """Enabled scenarios, or the one named (even if disabled)."""
        if scenario_id is None:
            return [s for s in self.scenarios if s.get("enabled", True)]
        found = [s for s in self.scenarios if s["id"] == scenario_id]
        if not found:
            raise ManifestError(f"unknown scenario: {scenario_id}")
        return found


def _require(cond, msg):
    if not cond:
        raise ManifestError(msg)


def _validate_scenario(s, seen):
    _require(isinstance(s, dict), "scenario is not an object")
    for field in ("id", "workspace", "target"):
        _require(isinstance(s.get(field), str) and s[field], f"scenario missing {field}")
    sid = s["id"]
    _require(sid not in seen, f"duplicate scenario id: {sid}")
    unknown = set(s) - SCENARIO_KEYS
    _require(not unknown, f"{sid}: unknown keys {sorted(unknown)}")
    _require(isinstance(s.get("enabled", True), bool), f"{sid}: enabled must be a boolean")
    for t in s.get("toggles", []):
        _require(t in TOGGLES, f"{sid}: unknown toggle {t!r}")
    _require(isinstance(s.get("steps", []), list), f"{sid}: steps must be a list")
    _require(isinstance(s.get("flags", []), list), f"{sid}: flags must be a list")
    overlay = s.get("overlay")
    if overlay is not None:
        _require(isinstance(overlay, dict), f"{sid}: overlay must be an object")
        extra = set(overlay) - {"workspaces"}
        _require(not extra, f"{sid}: overlay keys {sorted(extra)} must sit under "
                            "workspaces[{name}], not at the top level")
        wss = overlay.get("workspaces", [])
        _require(isinstance(wss, list), f"{sid}: overlay.workspaces must be a list")
        for w in wss:
            _require(isinstance(w, dict) and isinstance(w.get("name"), str),
                     f"{sid}: every overlay workspace needs a name")
    seen.add(sid)


def load_manifest(path):
    try:
        with open(path, encoding="utf-8") as f:
            doc = json.load(f)
    except (OSError, ValueError) as e:
        raise ManifestError(f"unreadable manifest {path}: {e}")
    _require(isinstance(doc, dict), "manifest is not an object")
    _require(doc.get("adapter") in ADAPTERS, f"unknown adapter: {doc.get('adapter')!r}")
    _require(isinstance(doc.get("scenarios"), list), "manifest has no scenarios list")
    seen = set()
    for s in doc["scenarios"]:
        _validate_scenario(s, seen)
    return Manifest(doc["adapter"], doc["scenarios"])


def main(argv):
    print("usage: check.py <compare|record|parity> ...", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
