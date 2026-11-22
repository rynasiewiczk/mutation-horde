"""Checker for the mutation controller validation fixtures (standard library only).

    python tool/mutation/validation/check.py <subcommand> ...

Exit codes: 0 pass, 1 a checked value failed, 2 setup or input error
(malformed or unreadable manifest, catalogue or descriptor).
"""
import argparse
import json
import os
import re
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


CLASSES = {"Killed": "detected", "Timeout": "detected", "Survived": "Survived",
           "NoCoverage": "NoCoverage", "CompileError": "CompileError",
           "RuntimeError": "RuntimeError", "Ignored": "Ignored"}


class Result:
    def __init__(self, code, failures=()):
        self.code = code
        self.failures = list(failures)


def _read_json(path, what):
    try:
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError) as e:
        raise ManifestError(f"unreadable {what} {path}: {e}")


def _read_text(path):
    if not path:
        return ""
    try:
        with open(path, encoding="utf-8", errors="replace") as f:
            return f.read()
    except OSError:
        return ""


def _histogram(report):
    """{file: {class: count}} and {file: {test file}} from a Stryker report."""
    test_of = {}
    for tf, body in (report.get("testFiles") or {}).items():
        for t in body.get("tests", []):
            test_of[t.get("id")] = tf
    hist, killers = {}, {}
    for path, body in (report.get("files") or {}).items():
        counts, ks = {}, set()
        for m in body.get("mutants", []):
            cls = CLASSES.get(m.get("status"), str(m.get("status")))
            counts[cls] = counts.get(cls, 0) + 1
            for k in m.get("killedBy") or []:
                ks.add(test_of.get(k, k))
        hist[path] = counts
        killers[path] = ks
    return hist, killers


def _count(prefix, text):
    return sum(1 for line in text.splitlines() if line.startswith(prefix))


def compare(report_path, expected_path, exit_code, stderr_path=None, stdout_path=None):
    """Judge one run against its oracle. Result.code: 0 pass, 1 fail, 2 driver error."""
    expected = _read_json(expected_path, "expected file")
    present = expected.get("report") == "present"
    have_report = bool(report_path) and report_path != "-" and os.path.exists(report_path)
    if not present and have_report:
        return Result(2, ["oracle says report: absent but a report was written"])
    report = None
    if present:
        if not have_report:
            return Result(2, ["oracle says report: present but the report is missing"])
        try:
            report = _read_json(report_path, "report")
        except ManifestError as e:
            return Result(2, [str(e)])

    failures = []
    if exit_code != expected.get("exit"):
        failures.append(f"exit code {exit_code}, expected {expected.get('exit')}")

    if report is not None:
        hist, killers = _histogram(report)
        want = expected.get("files", {})
        for path in sorted(set(hist) | set(want)):
            if path not in hist:
                failures.append(f"{path}: expected in the report, absent")
                continue
            if path not in want:
                failures.append(f"{path}: in the report, not expected")
                continue
            for cls in sorted(set(hist[path]) | set(want[path])):
                got, exp_n = hist[path].get(cls, 0), want[path].get(cls, 0)
                if got != exp_n:
                    failures.append(f"{path}: {cls} {got}, expected {exp_n}")
        for path, tests in expected.get("killedBy", {}).items():
            missing = set(tests) - killers.get(path, set())
            for t in sorted(missing):
                failures.append(f"{path}: killer test {t} missing")

    stderr, stdout = _read_text(stderr_path), _read_text(stdout_path)
    warns = [l[len("warning: "):] for l in stderr.splitlines() if l.startswith("warning: ")]
    for w in expected.get("warnings", []):
        if not any(w in line for line in warns):
            failures.append(f"missing warning containing {w!r}")
    if "newlySurvived" in expected:
        got = _count("newly survived:", stderr)
        if got != expected["newlySurvived"]:
            failures.append(f"newly survived {got}, expected {expected['newlySurvived']}")
    if "newSurvivors" in expected:
        m = re.search(r"(\d+) new mutants survived", stdout)
        got = int(m.group(1)) if m else 0
        if got != expected["newSurvivors"]:
            failures.append(f"new survivors {got}, expected {expected['newSurvivors']}")
    return Result(1 if failures else 0, failures)


def _cmd_compare(argv):
    ap = argparse.ArgumentParser(prog="check.py compare")
    ap.add_argument("report")
    ap.add_argument("expected")
    ap.add_argument("--exit", type=int, required=True, dest="exit_code")
    ap.add_argument("--stderr")
    ap.add_argument("--stdout")
    a = ap.parse_args(argv)
    try:
        res = compare(a.report, a.expected, a.exit_code, a.stderr, a.stdout)
    except ManifestError as e:
        print(f"error: {e}", file=sys.stderr)
        return 2
    for f in res.failures:
        print(f)
    return res.code


_ABS_PATH = re.compile(r"(?:[A-Za-z]:[/\\]|/(?:Users|home|tmp|var|private)/)")


def _portable(line):
    """The part of a warning before any absolute path, so no machine or user name is recorded."""
    m = _ABS_PATH.search(line)
    return (line[:m.start()] if m else line).strip()


def record(report_path, exit_code, stderr_path=None, stdout_path=None, killed_by=False):
    """Build an oracle from a golden run. Review the result by hand before committing it."""
    have = bool(report_path) and report_path != "-" and os.path.exists(report_path)
    doc = {"exit": exit_code, "report": "present" if have else "absent"}
    if have:
        hist, killers = _histogram(_read_json(report_path, "report"))
        doc["files"] = {f: dict(sorted(c.items())) for f, c in sorted(hist.items())}
        if killed_by:
            doc["killedBy"] = {f: sorted(k) for f, k in sorted(killers.items()) if k}
    stderr, stdout = _read_text(stderr_path), _read_text(stdout_path)
    warns = sorted({_portable(l[len("warning: "):]) for l in stderr.splitlines()
                    if l.startswith("warning: ")} - {""})
    if warns:
        doc["warnings"] = warns
    n = _count("newly survived:", stderr)
    if n:
        doc["newlySurvived"] = n
    m = re.search(r"(\d+) new mutants survived", stdout)
    if m:
        doc["newSurvivors"] = int(m.group(1))
    return doc


def _cmd_record(argv):
    ap = argparse.ArgumentParser(prog="check.py record")
    ap.add_argument("report")
    ap.add_argument("--exit", type=int, required=True, dest="exit_code")
    ap.add_argument("--stderr")
    ap.add_argument("--stdout")
    ap.add_argument("--killed-by", action="store_true")
    ap.add_argument("--out", required=True)
    a = ap.parse_args(argv)
    try:
        doc = record(a.report, a.exit_code, a.stderr, a.stdout, a.killed_by)
    except ManifestError as e:
        print(f"error: {e}", file=sys.stderr)
        return 2
    os.makedirs(os.path.dirname(os.path.abspath(a.out)), exist_ok=True)
    with open(a.out, "w", encoding="utf-8", newline="") as f:
        json.dump(doc, f, indent=2)
        f.write(chr(10))
    return 0


def main(argv):
    cmds = {"compare": _cmd_compare, "record": _cmd_record}
    if not argv or argv[0] not in cmds:
        print("usage: check.py <compare|record|parity> ...", file=sys.stderr)
        return 2
    return cmds[argv[0]](argv[1:])


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
