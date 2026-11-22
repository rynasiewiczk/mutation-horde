"""Checker for the mutation controller validation fixtures (standard library only).

    python tool/mutation/validation/check.py <subcommand> ...

Exit codes: 0 pass, 1 a checked value failed, 2 setup or input error
(malformed or unreadable manifest, catalogue or descriptor).
"""
import argparse
import json
import os
import re
import subprocess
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


def _snake(name):
    return re.sub(r"(?<!^)(?=[A-Z])", "_", name).lower()


def unit_path(adapter, unit):
    """File a language-neutral unit name maps to. Directories come before the last segment."""
    *dirs, leaf = unit.split("/")
    if adapter == "dart_mutant":
        return "/".join(["lib"] + dirs + [_snake(leaf) + ".dart"])
    if adapter in ("pit-maven", "pit-gradle"):
        return "/".join(["src/main/java/shop"] + dirs + [leaf + ".java"])
    if adapter == "stryker-net":
        return "/".join(["src/Shop"] + [d[:1].upper() + d[1:] for d in dirs] + [leaf + ".cs"])
    raise ManifestError(f"no file mapping for adapter {adapter!r}")


def _glob_regex(glob):
    out, i = [], 0
    while i < len(glob):
        if glob.startswith("**/", i):
            out.append("(?:.*/)?")
            i += 3
        elif glob.startswith("**", i):
            out.append(".*")
            i += 2
        elif glob[i] == "*":
            out.append("[^/]*")
            i += 1
        elif glob[i] == "?":
            out.append("[^/]")
            i += 1
        else:
            out.append(re.escape(glob[i]))
            i += 1
    return re.compile("".join(out) + r"\Z")


def _matches(path, globs):
    return any(_glob_regex(g).match(path) for g in globs)


def _load_catalogue(path):
    doc = _read_json(path, "catalogue")
    if not isinstance(doc, dict) or not isinstance(doc.get("scenarios"), list):
        raise ManifestError("catalogue has no scenarios list")
    seen = set()
    for c in doc["scenarios"]:
        if not isinstance(c, dict) or not isinstance(c.get("id"), str) or c["id"] in seen:
            raise ManifestError(f"catalogue entry without a unique id: {c!r}")
        seen.add(c["id"])
        units = c.get("units")
        if not isinstance(units, list) or not all(
                isinstance(u, dict) and isinstance(u.get("unit"), str) for u in units):
            raise ManifestError(f"{c['id']}: units must be a list of {{unit, method}}")
        for r in c.get("requires", []):
            if not (isinstance(r, str) and re.fullmatch(
                    r"(capability|command):[A-Za-z]+", r)):
                raise ManifestError(f"{c['id']}: bad requires predicate {r!r}")
        na = c.get("notApplicable", {})
        if not isinstance(na, dict):
            raise ManifestError(f"{c['id']}: notApplicable must be an object")
    return doc["scenarios"]


def _descriptor_facts(descriptor_dir, adapter):
    path = os.path.join(descriptor_dir, adapter + ".json")
    d = _read_json(path, "descriptor")
    try:
        ws = d["workspace"]
        adapter_block = ws["adapter"]
        sources = ws["sources"]
        return {"capabilities": set(adapter_block.get("capabilities", [])),
                "commands": set(adapter_block),
                "include": list(sources.get("include", [])),
                "exclude": list(sources.get("exclude", []))}
    except (KeyError, TypeError, AttributeError) as e:
        raise ManifestError(f"descriptor {path} lacks workspace facts: {e}")


def _holds(requires, facts):
    for r in requires:
        kind, _, name = r.partition(":")
        have = facts["capabilities"] if kind == "capability" else facts["commands"]
        if name not in have:
            return False
    return True


def applicable(entry, adapter, facts):
    return adapter not in entry.get("notApplicable", {}) and _holds(entry.get("requires", []), facts)


def _tracked_files(root):
    try:
        out = subprocess.run(["git", "ls-files", "-z", "--cached"], cwd=root, check=True,
                             capture_output=True).stdout.decode("utf-8")
    except (OSError, subprocess.CalledProcessError) as e:
        raise ManifestError(f"cannot list git-tracked files in {root}: {e}")
    return [f for f in out.split("\0") if f]


def parity(catalogue_path, fixtures_dir, descriptor_dir):
    """Cross-language check of every fixture under fixtures_dir against the catalogue."""
    try:
        catalogue = _load_catalogue(catalogue_path)
        failures = []
        try:
            names = sorted(n for n in os.listdir(fixtures_dir)
                           if os.path.isfile(os.path.join(fixtures_dir, n, "scenarios.json")))
        except OSError as e:
            raise ManifestError(f"cannot list fixtures: {e}")
        for name in names:
            root = os.path.join(fixtures_dir, name)
            manifest = load_manifest(os.path.join(root, "scenarios.json"))
            adapter = manifest.adapter
            facts = _descriptor_facts(descriptor_dir, adapter)
            ids = {s["id"] for s in manifest.scenarios}
            known = {c["id"] for c in catalogue}
            tag = f"{name} ({adapter})"
            for sid in sorted(ids - known):
                failures.append(f"{tag}: scenario {sid} is not in the catalogue")
            tracked = set(_tracked_files(root))
            mapped = set()
            for c in catalogue:
                if not applicable(c, adapter, facts):
                    continue
                if c["id"] not in ids:
                    failures.append(f"{tag}: catalogue scenario {c['id']} is missing "
                                    "although its requirements hold")
                for u in c["units"]:
                    path = unit_path(adapter, u["unit"])
                    mapped.add(path)
                    if path not in tracked:
                        failures.append(f"{tag}: scenario {c['id']}: unit file {path} is missing")
            for f in sorted(tracked - mapped):
                if _matches(f, facts["include"]) and not _matches(f, facts["exclude"]):
                    failures.append(f"{tag}: source file {f} is mapped by no catalogue unit")
        return Result(1 if failures else 0, failures)
    except ManifestError as e:
        return Result(2, [str(e)])


def _cmd_parity(argv):
    here = os.path.dirname(os.path.abspath(__file__))
    ap = argparse.ArgumentParser(prog="check.py parity")
    ap.add_argument("--catalogue", default=os.path.join(here, "catalogue.json"))
    ap.add_argument("--fixtures", default=here)
    ap.add_argument("--descriptors", default=os.path.join(
        here, "..", "core", "src", "main", "resources", "adapters"))
    a = ap.parse_args(argv)
    res = parity(a.catalogue, a.fixtures, a.descriptors)
    for f in res.failures:
        print(f, file=sys.stderr if res.code == 2 else sys.stdout)
    return res.code


def main(argv):
    cmds = {"compare": _cmd_compare, "record": _cmd_record, "parity": _cmd_parity}
    if not argv or argv[0] not in cmds:
        print("usage: check.py <compare|record|parity> ...", file=sys.stderr)
        return 2
    return cmds[argv[0]](argv[1:])


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
