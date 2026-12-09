"""Oracle check: a standalone tool's Stryker report against the plugin's (standard library only).

    python tool/mutation/validation/oracle.py compare --standalone A.json --plugin B.json [--files-only]

Both reports are mutation-testing-elements JSON. Compares only the files the plugin report covers. Compares total mutants, the per-status counts (Killed and Timeout counted together) and the score
(killed+timeout over killed+survived+noCoverage+timeout; Ignored, CompileError and RuntimeError are out of it).
Exit codes: 0 equal, 1 a value differs, 2 unreadable or malformed report.
"""
import argparse
import json
import sys

DETECTED = ("Killed", "Timeout")
SCORED = DETECTED + ("Survived", "NoCoverage")


class ReportError(Exception):
    """A report that cannot be read (exit 2)."""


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
