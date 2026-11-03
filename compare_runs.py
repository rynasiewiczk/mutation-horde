"""Compare two merged mutation reports mutant by mutant.

    python tool/mutation/compare_runs.py A.json B.json

Prints id-set differences, every status difference, and the count of
Survived<->Timeout flips (the plan's equivalence check requires zero).

Killed<->Timeout is listed but not counted as a difference: both are
"detected" in Stryker's scoring, and a slow kill near the per-mutant limit
(e.g. pumpAndSettle exhausting its fake-clock timeout over an endless
animation, ~95-130 s of real frames) lands on either side depending on load
and on the derived limit, which grows with N.

Exits 1 when the id sets differ, any counted status differs, or either side
has failed files.
"""
import collections
import json
import sys

DETECTED = {"Killed", "Timeout"}


def load(path):
    report = json.load(open(path, encoding="utf-8"))
    statuses = {
        m["id"]: m["status"]
        for f in report["files"].values()
        for m in f["mutants"]
    }
    return statuses, report.get("failedFiles") or {}


def classify(a, b):
    """Return (diffs, detected_equivalent) over ids present in both maps."""
    diffs, equivalent = [], []
    for i in sorted(a.keys() & b.keys()):
        if a[i] == b[i]:
            continue
        pair = (i, a[i], b[i])
        (equivalent if {a[i], b[i]} <= DETECTED else diffs).append(pair)
    return diffs, equivalent


def main(a_path, b_path):
    a, fa = load(a_path)
    b, fb = load(b_path)
    print(f"A: {len(a)} mutants, failed files {fa}")
    print(f"B: {len(b)} mutants, failed files {fb}")
    only_a, only_b = sorted(a.keys() - b.keys()), sorted(b.keys() - a.keys())
    print(f"only in A: {len(only_a)} {only_a[:10]}")
    print(f"only in B: {len(only_b)} {only_b[:10]}")
    diffs, equivalent = classify(a, b)
    flips = [d for d in diffs if {d[1], d[2]} == {"Survived", "Timeout"}]
    print(f"status differences: {len(diffs)}, Survived<->Timeout flips: {len(flips)}")
    for d in diffs:
        print("  ", *d)
    print(f"Killed<->Timeout (both detected, not counted): {len(equivalent)}")
    for d in equivalent:
        print("  ", *d)
    print("A:", dict(collections.Counter(a.values())))
    print("B:", dict(collections.Counter(b.values())))
    return 1 if only_a or only_b or diffs or fa or fb else 0


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:3]))
