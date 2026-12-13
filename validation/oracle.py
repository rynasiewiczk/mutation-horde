"""Oracle check: a standalone tool's Stryker report against the plugin's (standard library only).

    python tool/mutation/validation/oracle.py compare --standalone A.json --plugin B.json [--files-only]

Both reports are mutation-testing-elements JSON. Compares only the files the plugin report covers. Compares total mutants, the per-status counts (Killed and Timeout counted together) and the score
(killed+timeout over killed+survived+noCoverage+timeout; Ignored, CompileError and RuntimeError are out of it).
Exit codes: 0 equal, 1 a value differs, 2 unreadable or malformed report.

Also the logic behind validation/cli_session.sh: subcommands plan, marker, insert-marker, counts, ignore-check, reuse-check,
exit-ok (same exit codes: 0 ok, 1 a check failed, 2 unusable input or a workspace that does not fit the adapter).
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
    new = indent + comment.encode("utf-8") + eol
    bom = b""
    if line == 1:  # a BOM must stay the file's first bytes, a shebang its first line
        if target.startswith(b"\xef\xbb\xbf"):
            bom, lines[0] = b"\xef\xbb\xbf", target[3:]
        if lines[0].startswith(b"#!"):
            lines.insert(1, new)
            with open(path, "wb") as f:
                f.write(bom + b"\n".join(lines))
            return
        new = bom + new
    lines.insert(line - 1, new)
    with open(path, "wb") as f:
        f.write(b"\n".join(lines))


def append_comment(path, line, comment):
    """Appends ` <comment>` to 1-based `line`, keeping the file's line endings."""
    with open(path, "rb") as f:
        lines = f.read().split(b"\n")
    if not 1 <= line <= len(lines) - (1 if lines[-1] == b"" else 0):
        raise PlanError(f"{path} has no line {line}")
    t = lines[line - 1]
    cr = t.endswith(b"\r")
    lines[line - 1] = (t[:-1] if cr else t) + b" " + comment.encode("utf-8") + (b"\r" if cr else b"")
    with open(path, "wb") as f:
        f.write(b"\n".join(lines))


def lines_problems(report, line, expect_any=True):
    """Every mutant of a diff run covers the changed line (a block removal spans several); at least one exists unless `expect_any` is false."""
    muts = [m for f in report["files"].values() for m in f.get("mutants", [])]

    def span(m):
        loc = m.get("location", {})
        start = loc.get("start", {}).get("line")
        return start, loc.get("end", {}).get("line", start)
    out = [f"mutant at lines {span(m)} (changed line is {line})" for m in muts
           if not (span(m)[0] is not None and span(m)[0] <= line <= span(m)[1])]
    if expect_any and not muts:
        out.append("the diff run reported no mutant")
    return out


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


def _ignored_by(reason):
    """(path, line) a reason names after its last ' (ignored by ', or None; the same text the adapters write."""
    i = str(reason).rfind(" (ignored by ")
    if i < 0 and not str(reason).startswith("(ignored by "):
        return None
    tail = str(reason)[i + len(" (ignored by "):] if i >= 0 else str(reason)[len("(ignored by "):]
    m = re.match(r"([^)]*?):(\d+)\b", tail.split(")")[0])
    return (m.group(1).replace("\\", "/"), int(m.group(2))) if m else None


def ignore_problems(before, after, marker_file, marker_line, expected_delta=None):
    """The ignore case: the marker ignores exactly `expected_delta` mutants (default 1) and no mutant appears or vanishes.

    Counted by the mutants whose reason names the marker (path and line compared exactly, not as a substring), not by the
    change in the Ignored total: ignoring one mutant can change another's status (Stryker.NET stops filtering a block
    removal once its inner mutant is ignored), so the other statuses are not compared; the full-run and reuse cases
    already pin them."""
    expected = 1 if expected_delta is None else expected_delta
    b, a = summarise(before), summarise(after)
    out = []
    if b["mutants"] != a["mutants"]:
        out.append(f"total mutants changed: {b['mutants']} -> {a['mutants']}")
    want = marker_file.replace("\\", "/")
    names = {want, os.path.basename(want)}
    tag = f"{os.path.basename(marker_file)}:{marker_line}"
    named = 0
    for f in after["files"].values():
        for m in f.get("mutants", []):
            by = _ignored_by(m.get("statusReason", "")) if m.get("status") == "Ignored" else None
            if by and by[1] == marker_line and by[0] in names:
                named += 1
    if named != expected:
        out.append(f"{named} Ignored mutants name {tag}, expected {expected}")
    return out


def _config_workspace(path, name):
    try:
        with open(path, encoding="utf-8") as f:
            cfg = json.load(f)
        return next(w for w in cfg["workspaces"] if w.get("name") == name)
    except (OSError, ValueError, KeyError, StopIteration) as e:
        raise PlanError(f"no workspace {name!r} in {path}: {e!r}")


def main(argv):
    p = argparse.ArgumentParser(prog="oracle.py")
    sub = p.add_subparsers(dest="cmd", required=True)
    c = sub.add_parser("compare")
    c.add_argument("--standalone", required=True)
    c.add_argument("--plugin", required=True)
    c = sub.add_parser("plan", help="print dialect=, reuse=, since_warns= for a workspace; exit 2 when it does not fit the adapter")
    c.add_argument("--config", required=True)
    c.add_argument("--workspace", required=True)
    c.add_argument("--adapter", required=True)
    c = sub.add_parser("marker", help="print the marker comment for a dialect")
    c.add_argument("--dialect", required=True)
    c.add_argument("--filter", default=None)
    c.add_argument("--reason", required=True)
    c = sub.add_parser("insert-marker")
    c.add_argument("--file", required=True)
    c.add_argument("--line", type=int, required=True)
    c.add_argument("--comment", required=True)
    c = sub.add_parser("append-comment")
    c.add_argument("--file", required=True)
    c.add_argument("--line", type=int, required=True)
    c.add_argument("--comment", required=True)
    c = sub.add_parser("lines-check", help="every mutant of a report is on --line")
    c.add_argument("--report", required=True)
    c.add_argument("--line", type=int, required=True)
    c.add_argument("--allow-empty", action="store_true")
    c = sub.add_parser("counts", help="print total=, ignored=, unknown= of a report")
    c.add_argument("--report", required=True)
    c = sub.add_parser("ignore-check")
    c.add_argument("--before", required=True)
    c.add_argument("--after", required=True)
    c.add_argument("--file", required=True)
    c.add_argument("--line", type=int, required=True)
    c.add_argument("--expected-delta", type=int, default=None)
    c = sub.add_parser("reuse-check")
    c.add_argument("--log", required=True)
    c.add_argument("--not-all", action="store_true")
    c = sub.add_parser("exit-ok")
    c.add_argument("--case", required=True, choices=sorted(EXIT_CODES))
    c.add_argument("--rc", type=int, required=True)
    args = p.parse_args(argv)
    try:
        if args.cmd == "plan":
            plan = session_plan(_config_workspace(args.config, args.workspace), args.adapter)
            print(f"dialect={plan['dialect']}\nreuse={int(plan['reuse'])}\nsince_warns={int(plan['since_warns'])}")
            return 0
        if args.cmd == "marker":
            print(marker_comment(args.dialect, args.filter, args.reason))
            return 0
        if args.cmd == "insert-marker":
            insert_marker(args.file, args.line, args.comment)
            return 0
        if args.cmd == "append-comment":
            append_comment(args.file, args.line, args.comment)
            return 0
        if args.cmd == "counts":
            s = summarise(load(args.report))
            print(f"total={s['mutants']}\nignored={s['statuses'].get('Ignored', 0)}\nunknown={','.join(s['unknown'])}")
            return 0
        if args.cmd == "ignore-check":
            problems = ignore_problems(load(args.before), load(args.after), args.file, args.line, args.expected_delta)
        elif args.cmd == "lines-check":
            problems = lines_problems(load(args.report), args.line, expect_any=not args.allow_empty)
        elif args.cmd == "reuse-check":
            with open(args.log, encoding="utf-8", errors="replace") as f:
                problems = reuse_problems(f.read(), expect_all=not args.not_all)
        elif args.cmd == "exit-ok":
            return 0 if exit_ok(args.case, args.rc) else 1
        else:
            problems = differences(load(args.standalone), load(args.plugin))
    except (ReportError, PlanError, OSError) as e:
        print(f"error: {e}", file=sys.stderr)
        return 2
    if problems:
        print("FAIL " + args.cmd)
        for d in problems:
            print(f"  {d}")
        return 1
    print("PASS " + args.cmd)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
