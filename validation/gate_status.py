"""Dogfooding gate status from the spec's friction log (standard library only).

    python tool/mutation/validation/gate_status.py <spec.md>

Reads the table under "## Friction log". Reports open Blockers, open Majors and every other open entry, and prints
the sign-off line template when the gate holds. Session counts are not in the log, so they stay a hand check.
Exit codes: 0 gate holds, 1 a Blocker or Major is open, 2 the table is missing or malformed.
"""
import re
import sys

COLUMNS = ["id", "date", "adapter", "ide", "severity", "description", "status"]
SEVERITIES = ("Blocker", "Major", "Minor")


class LogError(Exception):
    """A friction log that cannot be read (exit 2)."""


def parse(text):
    m = re.search(r"(?m)^## Friction log\s*$", text)
    if not m:
        raise LogError("no '## Friction log' section")
    body = re.split(r"(?m)^## ", text[m.end():], maxsplit=1)[0]
    rows = [l for l in body.splitlines() if l.lstrip().startswith("|")]
    if len(rows) < 2:
        raise LogError("no friction log table")
    entries = []
    for line in rows[2:]:
        cells = [c.strip() for c in line.strip().strip("|").split("|")]
        if len(cells) != len(COLUMNS):
            raise LogError(f"row has {len(cells)} cells, expected {len(COLUMNS)}: {line}")
        e = dict(zip(COLUMNS, cells))
        if e["severity"] not in SEVERITIES:
            raise LogError(f"entry {e['id']}: severity must be Blocker, Major or Minor, got '{e['severity']}'")
        if not e["status"]:
            raise LogError(f"entry {e['id']}: empty status")
        entries.append(e)
    return entries


def is_open(e):
    return e["status"].lower().startswith("open")


def evaluate(entries):
    """(failures, open entries not blocking). A Major is closed when fixed or deferred with a workaround."""
    fails, rest = [], []
    for e in entries:
        s = e["status"].lower()
        if e["severity"] == "Blocker" and not s.startswith("fixed"):
            fails.append(f"Blocker {e['id']} not fixed: {e['status']}")
        elif e["severity"] == "Major" and not (s.startswith("fixed") or (s.startswith("deferred") and "workaround" in s)):
            fails.append(f"Major {e['id']} neither fixed nor deferred with a workaround: {e['status']}")
        elif is_open(e):
            rest.append(e)
    return fails, rest


def main(argv):
    if len(argv) != 1:
        print("usage: gate_status.py <spec.md>", file=sys.stderr)
        return 2
    try:
        with open(argv[0], encoding="utf-8") as f:
            entries = parse(f.read())
    except (OSError, LogError) as e:
        print(f"error: {e}", file=sys.stderr)
        return 2
    fails, rest = evaluate(entries)
    print(f"{len(entries)} entries")
    for f in fails:
        print(f"FAIL {f}")
    for e in rest:
        print(f"OPEN {e['severity']} {e['id']}: {e['description']}")
    if fails:
        return 1
    print("PASS friction log")
    print("Signed off: <date>, plugin <commit>, zip SHA-256 <...>, IDE <build>, Blocker 0 / Major 0 open")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
