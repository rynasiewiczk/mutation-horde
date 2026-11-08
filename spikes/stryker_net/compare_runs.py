"""Compare mutant ids, statuses and test ids between two Stryker mutation-report.json files."""
import json, sys
a, b = (json.load(open(p, encoding="utf-8")) for p in sys.argv[1:3])
def muts(r): return {(f.split("\\")[-1], m["id"]): (m["mutatorName"], m["location"]["start"]["line"], m["status"], tuple(m.get("coveredBy") or []), tuple(m.get("killedBy") or [])) for f, d in r["files"].items() for m in d["mutants"]}
ma, mb = muts(a), muts(b)
print("mutant keys equal:", ma.keys() == mb.keys(), "| entries equal:", ma == mb)
ta = {t["id"]: t["name"] for d in a.get("testFiles", {}).values() for t in d["tests"]}
tb = {t["id"]: t["name"] for d in b.get("testFiles", {}).values() for t in d["tests"]}
print("tests:", len(ta), "| test ids equal:", ta == tb)
print("testFiles keys:", list(a.get("testFiles", {}))[:3])
k = next(iter(ma.items())); print("sample:", k)
print("coveredBy empty count:", sum(1 for v in ma.values() if not v[3]), "/", len(ma), "| killed without killedBy:", sum(1 for v in ma.values() if v[2]=="Killed" and not v[4]))
print("top-level keys:", list(a))
