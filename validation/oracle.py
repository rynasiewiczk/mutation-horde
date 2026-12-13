"""Oracle check: a standalone tool's Stryker report against the plugin's (standard library only).

    python tool/mutation/validation/oracle.py compare --standalone A.json --plugin B.json [--files-only]

Both reports are mutation-testing-elements JSON. Compares only the files the plugin report covers. Compares total mutants, the per-status counts (Killed and Timeout counted together) and the score
(killed+timeout over killed+survived+noCoverage+timeout; Ignored, CompileError and RuntimeError are out of it).
Exit codes: 0 equal, 1 a value differs, 2 unreadable or malformed report.
"""
import argparse
import json
import os
import re
import sys

DETECTED = ("Killed", "Timeout")
SCORED = DETECTED + ("Survived", "NoCoverage")
STATUSES = DETECTED + ("Survived", "NoCoverage", "Ignored", "CompileError", "RuntimeError")

# adapter -> the ignoreMarkerDialect its workspace must use (the descriptors' value; dart_mutant has none, so the default)
DIALECTS = {"pit": "pit", "dotnet": "stryker", "dart": "mutation-ignore", "strykerjs": "stryker-js"}
# case -> exit codes the CLI may return for it (0 ok, 2 below break or over max survivors, 3 no score, 130 interrupted)
EXIT_CODES = {"full": {0, 2}, "reuse": {0, 2}, "edit": {0, 2}, "ignore": {0, 2}, "diff": {0, 2, 3}, "cancel": {130}}


class ReportError(Exception):
    """A report that cannot be read (exit 2)."""


class PlanError(Exception):
    """A session setup that cannot run (exit 2)."""


def load(path):
    try:
        with open(path, encoding="utf-8") as f:
            doc = json.load(f)
    except (OSError, ValueError) as e:
        raise ReportError(f"unreadable report {path}: {e}")
    if not isinstance(doc, dict) or not isinstance(doc.get("files"), dict):
        raise ReportError(f"not a Stryker report (no files object): {path}")
    return doc


def _norm(path):
    return path.replace("\\", "/")


def restrict(standalone, plugin):
    """The standalone report cut to the files the plugin report covers (it lists the whole project).

    A file matches when one path is a suffix of the other, after turning backslashes into slashes."""
    mine = [_norm(p) for p in plugin["files"]]
    keep = {p: b for p, b in standalone["files"].items()
            if any(_norm(p).endswith("/" + m) or _norm(p) == m or m.endswith("/" + _norm(p)) for m in mine)}
    return {**standalone, "files": keep}


def summarise(report):
    """{'mutants': n, 'statuses': {status: n}, 'score': percent or None}."""
    statuses = {}
    for body in report["files"].values():
        for m in body.get("mutants", []):
            s = str(m.get("status"))
            statuses[s] = statuses.get(s, 0) + 1
    scored = sum(statuses.get(s, 0) for s in SCORED)
    detected = sum(statuses.get(s, 0) for s in DETECTED)
    return {"mutants": sum(statuses.values()), "statuses": statuses,
            "unknown": sorted(k for k in statuses if k not in STATUSES),
            "score": None if scored == 0 else round(100.0 * detected / scored, 2)}


def _bucketed(statuses):
    out = {}
    for s, n in statuses.items():
        key = "Detected (Killed+Timeout)" if s in DETECTED else s
        out[key] = out.get(key, 0) + n
    return out


def differences(standalone, plugin):
    standalone = restrict(standalone, plugin)
    a, b = summarise(standalone), summarise(plugin)
    out = []
    if not standalone["files"]:
        out.append("no standalone file matches the plugin report's files")
    if a["mutants"] != b["mutants"]:
        out.append(f"mutant count: standalone {a['mutants']}, plugin {b['mutants']}")
    # Killed and Timeout are one "Detected" bucket: which of the two a mutant gets depends on the run's timeout setting.
    sa, sb = _bucketed(a["statuses"]), _bucketed(b["statuses"])
    for s in sorted(set(sa) | set(sb)):
        x, y = sa.get(s, 0), sb.get(s, 0)
        if x != y:
            out.append(f"{s}: standalone {x}, plugin {y}")
    if a["score"] != b["score"]:
        out.append(f"score: standalone {a['score']}, plugin {b['score']}")
    return out


def session_plan(workspace, adapter):
    """What `cli_session.sh` expects of one workspace of `.mutation-controller.json`, from the config the CLI really runs."""
    if adapter not in DIALECTS:
        raise PlanError(f"unknown adapter {adapter!r} (one of {', '.join(sorted(DIALECTS))})")
    a = workspace.get("adapter", {})
    dialect = a.get("ignoreMarkerDialect", "mutation-ignore")
    if dialect != DIALECTS[adapter]:
        raise PlanError(f"the workspace's ignoreMarkerDialect is {dialect!r}, {adapter} expects {DIALECTS[adapter]!r}")
    caps = a.get("capabilities", [])
    return {"dialect": dialect,
            "reuse": "fileTarget" in caps and "listImports" in a,
            "since_warns": "changedLines" not in caps}


def marker_comment(dialect, flt, reason):
    if dialect == "pit":
        return f"// mutation-ignore next-line{' ' + flt if flt else ''} : {reason}"
    if dialect == "stryker":
        return f"// Stryker disable once {flt or 'all'} : {reason}"
    if dialect == "stryker-js":
        return f"// Stryker disable next-line {flt or 'all'}: {reason}"
    if dialect == "mutation-ignore":
        return f"// mutation-ignore next-line{' ' + flt if flt else ''} : {reason}"
    raise PlanError(f"unknown dialect {dialect!r}")


def insert_marker(path, line, comment):
    """Inserts `comment` above 1-based `line`, with that line's indentation and the file's line endings."""
    with open(path, "rb") as f:
        data = f.read()
    lines = data.split(b"\n")
    if not 1 <= line <= len(lines) - (1 if lines[-1] == b"" else 0):
        raise PlanError(f"{path} has no line {line}")
    target = lines[line - 1]
    eol = b"\r" if target.endswith(b"\r") else b""
    indent = target[:len(target) - len(target.lstrip(b" \t"))]
    lines.insert(line - 1, indent + comment.encode("utf-8") + eol)
    with open(path, "wb") as f:
        f.write(b"\n".join(lines))


def exit_ok(case, rc):
    return rc in EXIT_CODES[case]


def reuse_problems(log, expect_all=True):
    m = re.search(r"Reused (\d+) of (\d+) files", log)
    if not m:
        return ["the log has no 'Reused N of M files' line"]
    n, total = int(m.group(1)), int(m.group(2))
    if expect_all and (total == 0 or n != total):
        return [f"expected every file reused, log says {n} of {total}"]
    return []


def ignore_problems(before, after, marker_file, marker_line, expected_delta=None):
    """The ignore case: Ignored grows by the delta, nothing else changes except what moved into Ignored."""
    b, a = summarise(before), summarise(after)
    out = []
    if b["mutants"] != a["mutants"]:
        out.append(f"total mutants changed: {b['mutants']} -> {a['mutants']}")
    delta = a["statuses"].get("Ignored", 0) - b["statuses"].get("Ignored", 0)
    if delta < 1 or (expected_delta is not None and delta != expected_delta):
        out.append(f"Ignored delta {delta}, expected {'at least 1' if expected_delta is None else expected_delta}")
    bb, ab = _bucketed(b["statuses"]), _bucketed(a["statuses"])
    for s in sorted((set(bb) | set(ab)) - {"Ignored"}):
        if ab.get(s, 0) > bb.get(s, 0):
            out.append(f"{s} grew: {bb.get(s, 0)} -> {ab.get(s, 0)}")
    tag = f"{os.path.basename(marker_file)}:{marker_line}"
    if not any(m.get("status") == "Ignored" and tag in str(m.get("statusReason", ""))
               for f in after["files"].values() for m in f.get("mutants", [])):
        out.append(f"no Ignored mutant has a reason naming {tag}")
    return out


def main(argv):
    p = argparse.ArgumentParser(prog="oracle.py")
    sub = p.add_subparsers(dest="cmd", required=True)
    c = sub.add_parser("compare")
    c.add_argument("--standalone", required=True)
    c.add_argument("--plugin", required=True)
    args = p.parse_args(argv)
    try:
        diffs = differences(load(args.standalone), load(args.plugin))
    except ReportError as e:
        print(f"error: {e}", file=sys.stderr)
        return 2
    if diffs:
        print("FAIL oracle")
        for d in diffs:
            print(f"  {d}")
        return 1
    print("PASS oracle")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
