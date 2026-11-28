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
IGNORE_GUARD_REASON = "tested despite matching ignore"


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
            if cls == "RuntimeError" and IGNORE_GUARD_REASON in str(m.get("statusReason") or ""):
                cls = "IgnoreGuard"
            counts[cls] = counts.get(cls, 0) + 1
            for k in m.get("killedBy") or []:
                ks.add(test_of.get(k, k))
        hist[path] = counts
        killers[path] = ks
    return hist, killers


def _intents(expected):
    """The oracle's intent assertions, validated: [{file, status, reasonContains}]."""
    intents = expected.get("intents", [])
    if not isinstance(intents, list) or not all(
            isinstance(i, dict) and all(isinstance(i.get(k), str) and i[k] for k in ("file", "status"))
            and isinstance(i.get("reasonContains", ""), str)
            for i in intents):
        raise ManifestError("expected file: intents must be a list of {file, status, reasonContains?}")
    return intents


def _count(prefix, text):
    return sum(1 for line in text.splitlines() if line.startswith(prefix))


def _contradiction(exit_ok, exit_code, expected, message):
    """A report that contradicts the oracle is a driver error, unless the exit code is already wrong (a FAIL)."""
    if exit_ok:
        return Result(2, [message])
    return Result(1, [f"exit code {exit_code}, expected {expected.get('exit')}", message])


def compare(report_path, expected_path, exit_code, stderr_path=None, stdout_path=None):
    """Judge one run against its oracle. Result.code: 0 pass, 1 fail, 2 driver error."""
    expected = _read_json(expected_path, "expected file")
    present = expected.get("report") == "present"
    have_report = bool(report_path) and report_path != "-" and os.path.exists(report_path)
    exit_ok = exit_code == expected.get("exit")
    if not present and have_report:
        return _contradiction(exit_ok, exit_code, expected, "oracle says report: absent but a report was written")
    report = None
    if present:
        if not have_report:
            return _contradiction(exit_ok, exit_code, expected, "oracle says report: present but the report is missing")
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
        if want == "*":  # histogram deliberately not asserted (e.g. a flaky test's kills)
            want = {p: dict(c) for p, c in hist.items()}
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
            got = killers.get(path, set())
            for t in sorted(set(tests) - got):
                failures.append(f"{path}: killer test {t} missing")
            for t in sorted(got - set(tests)):
                failures.append(f"{path}: unexpected killer test {t}")

    if report is not None:
        # An intent says what a mutant is reported as and why: a histogram cannot tell a rule's Ignored from a marker's.
        try:
            intents = _intents(expected)
        except ManifestError as e:
            return Result(2, [str(e)])
        for i in intents:
            mutants = ((report.get("files") or {}).get(i["file"]) or {}).get("mutants", [])
            if not any(m.get("status") == i["status"] and i.get("reasonContains", "") in str(m.get("statusReason") or "")
                       for m in mutants):
                failures.append(f"{i['file']}: no {i['status']} mutant whose reason contains {i.get('reasonContains', '')!r}")

    stderr, stdout = _read_text(stderr_path), _read_text(stdout_path)
    warns = [l[len("warning: "):] for l in stderr.splitlines() if l.startswith("warning: ")]
    for w in expected.get("warnings", []):
        if not any(w in line for line in warns):
            failures.append(f"missing warning containing {w!r}")
    for w in expected.get("warningsAbsent", []):
        if any(w in line for line in warns):
            failures.append(f"unexpected warning containing {w!r}")
    for sub in expected.get("stderrContains", []):
        if sub not in stderr:
            failures.append(f"stderr lacks {sub!r}")
    for sub in expected.get("stderrLacks", []):
        if sub in stderr:
            failures.append(f"stderr has {sub!r}")
    for sub in expected.get("stdoutContains", []):
        if sub not in stdout:
            failures.append(f"stdout lacks {sub!r}")
    for sub in expected.get("stdoutLacks", []):
        if sub in stdout:
            failures.append(f"stdout has {sub!r}")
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
    m = re.search(r"(\d+) new mutants survived", stdout)
    if m:
        doc["newSurvivors"] = int(m.group(1))
    n = _count("newly survived:", stderr)
    if n or m:
        doc["newlySurvived"] = n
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
                    r"capability:[A-Za-z]+|command:(listTargets|listImports)", r)):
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


def _known_capabilities(descriptor_dir):
    """Every capability any descriptor in descriptor_dir declares (read, never restated)."""
    known = set()
    try:
        names = [n for n in os.listdir(descriptor_dir) if n.endswith(".json") and n != "index.json"]
    except OSError as e:
        raise ManifestError(f"cannot list descriptors: {e}")
    for n in names:
        d = _read_json(os.path.join(descriptor_dir, n), "descriptor")
        try:
            known |= set(d["workspace"]["adapter"].get("capabilities", []))
        except (KeyError, TypeError, AttributeError):
            continue
    return known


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


def _not_applicable_failures(catalogue, descriptor_dir):
    """An entry with requires may not exempt an adapter whose descriptor meets them: it would hide a gap.

    An entry without requires is a plain exemption (nothing for a descriptor to meet), so it is left alone.
    """
    failures = []
    for c in catalogue:
        requires = c.get("requires", [])
        if not requires:
            continue
        for adapter, why in sorted(c.get("notApplicable", {}).items()):
            if not os.path.isfile(os.path.join(descriptor_dir, adapter + ".json")):
                continue
            if _holds(requires, _descriptor_facts(descriptor_dir, adapter)):
                failures.append(
                    f"catalogue scenario {c['id']} is notApplicable for {adapter} ({why}) "
                    f"although its descriptor meets requires {', '.join(requires)}")
    return failures


def _adapter_equal(want, got, extract_dir):
    """A descriptor value against the config the wizard wrote: ${adapterDir} becomes the extracted adapter
    folder and any ${answer:x} matches whatever the user answered."""
    if isinstance(want, dict) and isinstance(got, dict):
        return set(want) == set(got) and all(_adapter_equal(want[k], got[k], extract_dir) for k in want)
    if isinstance(want, list) and isinstance(got, list):
        return len(want) == len(got) and all(_adapter_equal(w, g, extract_dir) for w, g in zip(want, got))
    if isinstance(want, str) and isinstance(got, str):
        want = want.replace("${adapterDir}", "${workspaceRoot}/.mutation/adapters/" + extract_dir)
        parts = re.split(r"\$\{answer:[^}]*\}", want)
        pattern = ".*".join(re.escape(x) for x in parts)
        return re.fullmatch(pattern, got) is not None
    return want == got


def config_drift(root, descriptor):
    """Failures where the fixture's committed .mutation-controller.json is not what the descriptor makes the
    Configuration wizard write, so the run would only reach a current config through a legacy shim."""
    path = os.path.join(root, ".mutation-controller.json")
    if not os.path.isfile(path):
        return []
    try:
        want = descriptor["workspace"]["adapter"]
        got = _read_json(path, "fixture config")["workspaces"][0]["adapter"]
    except (KeyError, IndexError, TypeError) as e:
        raise ManifestError(f"{path}: no workspaces[0].adapter to compare: {e}")
    extract_dir = descriptor.get("adapter", descriptor.get("id", ""))
    failures = []
    for key in sorted(set(want) | set(got)):
        if key not in got:
            failures.append(f"{key}: in the descriptor, missing from the committed config")
        elif key not in want:
            failures.append(f"{key}: in the committed config, not in the descriptor")
        elif not _adapter_equal(want[key], got[key], extract_dir):
            detail = ""
            if isinstance(want[key], list) and all(isinstance(x, str) for x in want[key] + got[key]):
                detail = f" (descriptor only: {sorted(set(want[key]) - set(got[key]))}, config only: {sorted(set(got[key]) - set(want[key]))})"
            failures.append(f"{key}: differs from the descriptor{detail}")
    return failures


def parity(catalogue_path, fixtures_dir, descriptor_dir):
    """Cross-language check of every fixture under fixtures_dir against the catalogue."""
    try:
        catalogue = _load_catalogue(catalogue_path)
        known = _known_capabilities(descriptor_dir)
        for c in catalogue:
            for r in c.get("requires", []):
                kind, _, name = r.partition(":")
                if kind == "capability" and name not in known:
                    raise ManifestError(f"{c['id']}: no descriptor declares capability {name!r}")
        failures = _not_applicable_failures(catalogue, descriptor_dir)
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
            for f in config_drift(root, _descriptor(descriptor_dir, adapter)):
                failures.append(f"{tag}: .mutation-controller.json {f}")
            tracked = set(_tracked_files(root))
            mapped = set()
            disabled = {s["id"] for s in manifest.scenarios if not s.get("enabled", True)}
            for c in catalogue:
                if not applicable(c, adapter, facts):
                    continue
                if c["id"] in disabled:
                    failures.append(f"{tag}: catalogue scenario {c['id']} is disabled "
                                    "although its requirements hold")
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


# ---- driver helpers (used by validate.sh) -------------------------------------------------

import shlex  # noqa: E402
import shutil  # noqa: E402

TOGGLE_SUFFIX = ".toggle-"


def _descriptor(descriptor_dir, adapter):
    return _read_json(os.path.join(descriptor_dir, adapter + ".json"), "descriptor")


def _is_windows():
    return os.name == "nt"


def deep_merge(base, overlay):
    """Overlay onto base. Objects merge key by key; `workspaces` lists merge by name; other lists replace."""
    for key, value in overlay.items():
        if isinstance(value, dict) and isinstance(base.get(key), dict):
            deep_merge(base[key], value)
        elif key == "workspaces" and isinstance(value, list) and isinstance(base.get(key), list):
            by_name = {w.get("name"): w for w in base[key]}
            for w in value:
                if w.get("name") in by_name:
                    deep_merge(by_name[w["name"]], w)
                else:
                    base[key].append(w)
        else:
            base[key] = value
    return base


def plan(catalogue_path, fixture_dir, descriptor_dir, scenario_id=None):
    """Lines `RUN <id>`, or `SKIP <id> <reason>`, for one fixture."""
    catalogue = {c["id"]: c for c in _load_catalogue(catalogue_path)}
    manifest = load_manifest(os.path.join(fixture_dir, "scenarios.json"))
    facts = _descriptor_facts(descriptor_dir, manifest.adapter)
    listed = {s["id"]: s for s in manifest.scenarios}
    wanted = [scenario_id] if scenario_id else list(listed) + [c for c in catalogue if c not in listed]
    lines = []
    for sid in wanted:
        s, c = listed.get(sid), catalogue.get(sid)
        if s is None and c is None:
            raise ManifestError(f"unknown scenario: {sid}")
        if c is not None and not applicable(c, manifest.adapter, facts):
            lines.append(("SKIP", sid, _skip_reason(c, manifest.adapter, facts)))
        elif s is None:
            continue  # applicable but not in this fixture: parity reports it
        elif not s.get("enabled", True) and not scenario_id:
            lines.append(("SKIP", sid, "disabled"))
        else:
            lines.append(("RUN", sid, ""))
    return manifest.adapter, lines


def _skip_reason(entry, adapter, facts):
    na = entry.get("notApplicable", {})
    if adapter in na:
        return na[adapter]
    missing = [r for r in entry.get("requires", []) if not _holds([r], facts)]
    return "requires " + ", ".join(missing)


def scenario_vars(fixture_dir, scenario_id):
    """Shell assignments describing one scenario, for `eval` in validate.sh."""
    manifest = load_manifest(os.path.join(fixture_dir, "scenarios.json"))
    s = manifest.select(scenario_id)[0]
    flags = " ".join(shlex.quote(f) for f in s.get("flags", []))
    return "\n".join([
        f"ADAPTER_ID={shlex.quote(manifest.adapter)}",
        f"WORKSPACE={shlex.quote(s['workspace'])}",
        f"TARGET={shlex.quote(s['target'])}",
        f"EXPECT={shlex.quote(s.get('expect', s['id']))}",
        f"FLAGS=({flags})",
    ])


def scenario_steps(fixture_dir, scenario_id):
    """Tab separated steps: `patch <file>`, `commit`, `run <expect|->`. No steps means one run."""
    manifest = load_manifest(os.path.join(fixture_dir, "scenarios.json"))
    s = manifest.select(scenario_id)[0]
    steps = s.get("steps") or [{"run": True}]
    out = []
    for i, step in enumerate(steps):
        last = i == len(steps) - 1
        if "patch" in step:
            out.append(f"patch\t{step['patch']}")
        elif step.get("commit"):
            out.append("commit")
        elif "run" in step:
            expect = step.get("expect") or (s.get("expect", s["id"]) if last else "-")
            extra = " ".join(shlex.quote(f) for f in step.get("flags", [])) or "-"
            out.append(f"run\t{expect}\t{extra}\t{step.get('expectExit', 0)}")
        else:
            raise ManifestError(f"{s['id']}: step {i} is none of patch, commit, run")
    return out


def _tracked_and_new(root):
    try:
        out = subprocess.run(["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
                             cwd=root, check=True, capture_output=True).stdout.decode("utf-8")
    except (OSError, subprocess.CalledProcessError) as e:
        raise ManifestError(f"fixture {root} must be inside a git repository: {e}")
    return [f for f in out.split("\0") if f]


def prepare_scratch(fixture_dir, scenario_id, scratch, descriptor_dir, adapters_src):
    """Copy the fixture, apply toggles, ignore variant and overlay, then extract the adapter."""
    manifest = load_manifest(os.path.join(fixture_dir, "scenarios.json"))
    s = manifest.select(scenario_id)[0]
    for rel in _tracked_and_new(fixture_dir):
        src = os.path.join(fixture_dir, rel)
        if os.path.isfile(src):
            dst = os.path.join(scratch, rel)
            os.makedirs(os.path.dirname(dst), exist_ok=True)
            shutil.copy2(src, dst)
    for toggle in s.get("toggles", []):
        suffix = TOGGLE_SUFFIX + toggle
        found = 0
        for base, _dirs, files in os.walk(scratch):
            for f in files:
                if f.endswith(suffix):
                    os.replace(os.path.join(base, f), os.path.join(base, f[:-len(suffix)]))
                    found += 1
        if not found:
            raise ManifestError(f"{s['id']}: toggle {toggle} matches no *{suffix} file")
    if s.get("ignore"):
        variant = os.path.join(scratch, "ignore-variants", s["ignore"] + ".json")
        if not os.path.isfile(variant):
            raise ManifestError(f"{s['id']}: ignore variant {s['ignore']} not found")
        shutil.copyfile(variant, os.path.join(scratch, "mutation-ignore.json"))
    local = os.path.join(scratch, ".mutation-controller.local.json")
    wizard_local = os.path.join(scratch, "wizard-local.json")
    if os.path.exists(wizard_local):
        os.replace(wizard_local, local)
    if s.get("overlay"):
        base = _read_json(local, "local config") if os.path.exists(local) else {}
        shared = os.path.join(scratch, ".mutation-controller.json")
        known = {w.get("name") for w in (_read_json(shared, "config") if os.path.exists(shared) else {}).get("workspaces", [])}
        known |= {w.get("name") for w in base.get("workspaces", [])}
        for w in s["overlay"].get("workspaces", []):
            if w["name"] not in known:
                raise ManifestError(f"{s['id']}: overlay names workspace {w['name']!r}, which no config defines")
        with open(local, "w", encoding="utf-8", newline="") as f:
            json.dump(deep_merge(base, s["overlay"]), f, indent=2)
    extract_adapter(manifest.adapter, scratch, descriptor_dir, adapters_src)


def _adapter_files(src):
    """Files the plugin would bundle: git-tracked when src is in a repository, else every file."""
    try:
        out = subprocess.run(["git", "ls-files", "-z", "--cached"], cwd=src, check=True,
                             capture_output=True).stdout.decode("utf-8")
        tracked = [f for f in out.split("\0") if f]
        if tracked:
            return tracked
    except (OSError, subprocess.CalledProcessError):
        pass
    return [os.path.relpath(os.path.join(b, f), src).replace(os.sep, "/")
            for b, _d, fs in os.walk(src) for f in fs]


def extract_adapter(adapter_id, scratch, descriptor_dir, adapters_src):
    """Copy the bundled adapter files to .mutation/adapters/<adapter>/ (what the plugin extracts)."""
    d = _descriptor(descriptor_dir, adapter_id)
    name = d["adapter"]
    src = os.path.join(adapters_src, name)
    dest = os.path.join(scratch, ".mutation", "adapters", name)
    if not os.path.isdir(src):
        raise ManifestError(f"adapter {name} is not extracted: no source folder {src}")
    ex = d.get("extract", {})
    skip = list(ex.get("buildOutput", [])) + list(ex.get("exclude", [])) + ["test/**"]
    copied = 0
    for rel in _adapter_files(src):
        if _matches(rel, ex.get("include", [])) and not _matches(rel, skip):
            target = os.path.join(dest, rel)
            os.makedirs(os.path.dirname(target), exist_ok=True)
            shutil.copy2(os.path.join(src, rel), target)
            copied += 1
    if not copied:
        raise ManifestError(f"adapter {name} is not extracted: nothing matched extract.include")


def _answers(d, scratch):
    answers = {}
    for q in d.get("questions", []):
        value = q.get("default")
        src = q.get("defaultFrom")
        if src:
            rx = re.compile(src["pattern"])
            gx = _glob_regex(src["file"])
            for base, dirs, files in os.walk(scratch):
                dirs[:] = [x for x in dirs if not x.startswith(".")]
                for f in sorted(files):
                    rel = os.path.relpath(os.path.join(base, f), scratch).replace(os.sep, "/")
                    if gx.match(rel):
                        try:
                            m = rx.search(open(os.path.join(base, f), encoding="utf-8").read())
                        except OSError:
                            continue
                        if m and m.group(1):
                            value = m.group(1)
                            break
                if value and src:
                    break
        if value is not None:
            answers[q["id"]] = value
    return answers


def setup_commands(adapter_id, scratch, descriptor_dir):
    """The descriptor's setup steps as argv lists: wizard-run installs, then the adapter's `prepare`."""
    d = _descriptor(descriptor_dir, adapter_id)
    answers = _answers(d, scratch)
    adapter_dir = os.path.join(scratch, ".mutation", "adapters", d["adapter"])
    win = _is_windows()
    raw = []
    for p in d.get("prerequisites", []):
        inst = p.get("install")
        if inst and inst.get("runBy") == "wizard":
            argv = list(inst["command"])
            if win and inst.get("windows", {}).get("executable"):
                argv[0] = inst["windows"]["executable"]
            raw.append(argv)
    block = d.get("workspace", {}).get("adapter", {})
    prepare = (block.get("windows", {}).get("prepare") if win else None) or block.get("prepare")
    if prepare:
        raw.append(list(prepare))

    def expand(arg):
        arg = arg.replace("${adapterDir}", adapter_dir).replace("${workspaceRoot}", scratch)
        return re.sub(r"\$\{answer:([^}]+)\}", lambda m: answers.get(m.group(1), ""), arg)

    return [[expand(a) for a in argv] for argv in raw]


def required_tools(adapter_id, descriptor_dir):
    """Executables the descriptor's tool prerequisites need on PATH."""
    d = _descriptor(descriptor_dir, adapter_id)
    tools = []
    for p in d.get("prerequisites", []):
        if p.get("kind") == "tool" and p.get("command"):
            exe = p["command"][0]
            if _is_windows() and p.get("windows", {}).get("executable"):
                exe = p["windows"]["executable"]
            tools.append(exe)
    return tools


def _cmd_plan(argv):
    ap = argparse.ArgumentParser(prog="check.py plan")
    ap.add_argument("fixture")
    ap.add_argument("--catalogue", required=True)
    ap.add_argument("--descriptors", required=True)
    ap.add_argument("--scenario")
    a = ap.parse_args(argv)
    adapter, lines = plan(a.catalogue, a.fixture, a.descriptors, a.scenario)
    print(f"ADAPTER\t{adapter}")
    for kind, sid, reason in lines:
        print(f"{kind}\t{sid}\t{reason}")
    return 0


def _cmd_vars(argv):
    print(scenario_vars(argv[0], argv[1]))
    return 0


def _cmd_steps(argv):
    for line in scenario_steps(argv[0], argv[1]):
        print(line)
    return 0


def _cmd_prepare(argv):
    ap = argparse.ArgumentParser(prog="check.py prepare")
    ap.add_argument("fixture")
    ap.add_argument("scenario")
    ap.add_argument("scratch")
    ap.add_argument("--descriptors", required=True)
    ap.add_argument("--adapters-src", required=True)
    a = ap.parse_args(argv)
    prepare_scratch(a.fixture, a.scenario, a.scratch, a.descriptors, a.adapters_src)
    return 0


def _cmd_tools(argv):
    missing = [t for t in required_tools(argv[1], argv[0]) if shutil.which(t) is None]
    for t in missing:
        print(f"missing tool on PATH: {t}", file=sys.stderr)
    return 2 if missing else 0


def _cmd_setup(argv):
    ap = argparse.ArgumentParser(prog="check.py setup")
    ap.add_argument("adapter")
    ap.add_argument("scratch")
    ap.add_argument("--descriptors", required=True)
    a = ap.parse_args(argv)
    for cmd in setup_commands(a.adapter, a.scratch, a.descriptors):
        try:
            done = subprocess.run(cmd, cwd=a.scratch)
        except OSError as e:
            raise ManifestError(f"missing tool {cmd[0]}: {e}")
        if done.returncode != 0:
            raise ManifestError(f"setup step failed ({done.returncode}): {' '.join(cmd)}")
    return 0


def _cmd_merge_overlay(argv):
    local, overlay = argv
    base = _read_json(local, "local config") if os.path.exists(local) else {}
    merged = deep_merge(base, _read_json(overlay, "overlay"))
    with open(local, "w", encoding="utf-8", newline="") as f:
        json.dump(merged, f, indent=2)
    return 0


def main(argv):
    sys.stdout.reconfigure(newline=chr(10))  # validate.sh reads this output; no CR on Windows
    cmds = {"compare": _cmd_compare, "record": _cmd_record, "parity": _cmd_parity,
            "plan": _cmd_plan, "vars": _cmd_vars, "steps": _cmd_steps,
            "prepare": _cmd_prepare, "tools": _cmd_tools, "setup": _cmd_setup,
            "merge-overlay": _cmd_merge_overlay}
    if not argv or argv[0] not in cmds:
        print("usage: check.py <" + "|".join(cmds) + "> ...", file=sys.stderr)
        return 2
    try:
        return cmds[argv[0]](argv[1:])
    except ManifestError as e:
        print(f"error: {e}", file=sys.stderr)
        return 2
    except Exception as e:  # a malformed input must not read as a scenario FAIL
        print(f"error: {type(e).__name__}: {e}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
