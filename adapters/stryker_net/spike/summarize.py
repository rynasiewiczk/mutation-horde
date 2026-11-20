"""Flatten a Stryker.NET mutation-report.json (or a baseline stryker-report.json) to a sorted TSV, or diff two TSVs.

    python -I summarize.py tsv REPORT.json > out.tsv
    python -I summarize.py diff FRESH.tsv OTHER.tsv      (exit 1 when any mutant's status differs)

A mutant is keyed by file, mutator, start line:column and replacement, never by its run-local id. killedBy and
coveredBy are written as sorted test names so two runs compare although their test ids differ.
"""
import json
import sys

HEAD = ["file", "mutator", "line:col", "replacement", "status", "statusReason", "killedBy", "coveredBy"]


def rows(path):
    with open(path, encoding="utf-8") as f:
        report = json.load(f)
    names = {t["id"]: t["name"] for d in report.get("testFiles", {}).values() for t in d.get("tests", [])}
    out = []
    for file, data in report["files"].items():
        for m in data["mutants"]:
            loc = m["location"]["start"]
            names_of = lambda ids: ",".join(sorted(names.get(i, i) for i in (ids or [])))
            out.append([file.replace("\\", "/").split("/")[-1], m["mutatorName"], f'{loc["line"]}:{loc["column"]}',
                        (m.get("replacement") or "").replace("\t", " ").replace("\n", " "), m["status"],
                        m.get("statusReason") or "", names_of(m.get("killedBy")), names_of(m.get("coveredBy"))])
    return sorted(out)


def read_tsv(path):
    with open(path, encoding="utf-8") as f:
        return [line.rstrip("\n").split("\t") for line in f.read().splitlines()[1:] if line]


def main():
    mode = sys.argv[1]
    if mode == "tsv":
        print("\t".join(HEAD))
        for r in rows(sys.argv[2]):
            print("\t".join(r))
        return 0
    fresh, other = ({tuple(r[:4]): r for r in read_tsv(p)} for p in sys.argv[2:4])
    bad = 0
    for key in sorted(fresh.keys() | other.keys()):
        a, b = fresh.get(key), other.get(key)
        if a is None or b is None:
            print(f"MISSING {'in-fresh' if a is None else 'in-run'} {key}")
            bad += 1
        elif a[4] != b[4]:
            print(f"STATUS {key[0]} {key[1]} {key[2]} {key[3]!r}: fresh={a[4]} run={b[4]} ({b[5] or 'no reason'})")
            bad += 1
        elif (a[6], a[7]) != (b[6], b[7]):
            print(f"FIELDS {key[0]} {key[2]}: same status {a[4]}; killedBy fresh={a[6]!r} run={b[6]!r}; coveredBy fresh={a[7]!r} run={b[7]!r}")
    print(f"status differences vs fresh full run: {bad} of {len(fresh)} mutants")
    return 1 if bad else 0


sys.exit(main())
