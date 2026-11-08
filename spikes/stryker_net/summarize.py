"""Summarise a Stryker mutation-report.json: per-file mutant counts by status."""
import json, sys, collections
r = json.load(open(sys.argv[1], encoding="utf-8"))
print("schemaVersion", r.get("schemaVersion"), "| testFiles:", "testFiles" in r)
for f, d in r["files"].items():
    c = collections.Counter(m["status"] for m in d["mutants"])
    print(f"  {f}: {dict(c)}")
