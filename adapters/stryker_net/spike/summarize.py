"""Flatten a Stryker.NET mutation-report.json (or a baseline stryker-report.json) to a sorted TSV, or diff two TSVs.

    python -I summarize.py tsv REPORT.json > out.tsv
    python -I summarize.py diff FRESH.tsv OTHER.tsv      (exit 1 when any mutant's status differs)
    python -I summarize.py verdict EVIDENCE_DIR          (writes EVIDENCE_DIR/verdict.json; exit 0 go, 1 no-go, 2 error)
    python -I summarize.py scrub REPORT.json ROOT...     (rewrites REPORT.json with each ROOT replaced by <work>)
    python -I summarize.py tool-version LIST.txt WORKDIR (prints dotnet-stryker's version; exit 2 if unknowable)

A mutant is keyed by file, mutator, start line:column and replacement, never by its run-local id. killedBy and
coveredBy are written as sorted test names so two runs compare although their test ids differ. tsv/diff key by
file basename (for reading); verdict keys by the repo-relative path, so same-named files stay apart.

verdict reads one evidence dir per tool version: a dir per case holding fresh-full.report.json and one or more
<run>.report.json, plus exit-codes.json ({"<case>/<run>": code}) and tool-version.txt. go needs every required
case to agree with its fresh run per mutant and to show results actually carried from the baseline.
"""
import json
import re
import sys
from pathlib import Path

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


VERDICT_VERSION = 1
REQUIRED = ("rerun-no-change", "dependency-edit", "uncommitted-dependency-edit", "uncommitted-source-edit", "test-edit")
PRECONDITION = ("seed-c0",)
INFORMATIONAL = ("naive-first-run", "no-master-default-target", "target-is-current-branch",
                 "baseline-written-from-dirty-tree", "carried-timeout", "target-a-b-a-branch", "target-a-b-a-detached",
                 "source-edit-with-test-project")
FRESH = "fresh-full"
# The only marker Stryker.NET 5.0.0 writes on a result copied from its baseline. If upstream renames it, carried
# reads 0 and the verdict fails safe (nothing-carried / not-carried), never go.
CARRIED = "Result based on previous run"
COVERING_TEST_CHANGED = "One or more covering tests changed"
FINAL = {"Killed", "Survived", "NoCoverage", "Timeout", "CompileError", "RuntimeError", "Ignored"}
UNRELIABLE_ORACLE = {"Timeout", "RuntimeError", "CompileError", "Pending"}


class EvidenceError(Exception):
    pass


def _repo_path(file):
    path = file.replace("\\", "/")
    return path.split("/repo/", 1)[1] if "/repo/" in path else path


def mutants(path):
    """{key: (status, statusReason, killedBy names, coveredBy names)} keyed by repo-relative path, mutator,
    start line:column and replacement. A duplicate key, an empty report or a non-final status is an EvidenceError."""
    try:
        with open(path, encoding="utf-8") as f:
            report = json.load(f)
        names = {t["id"]: t["name"] for d in report.get("testFiles", {}).values() for t in d.get("tests", [])}
        out = {}
        for file, data in report["files"].items():
            for m in data["mutants"]:
                loc = m["location"]["start"]
                key = (_repo_path(file), m["mutatorName"], f'{loc["line"]}:{loc["column"]}', m.get("replacement") or "")
                if key in out:
                    raise EvidenceError(f"duplicate mutant {key} in {path}")
                if m["status"] not in FINAL:
                    raise EvidenceError(f"non-final status {m['status']} in {path}")
                tests = lambda ids: tuple(sorted(names.get(i, i) for i in (ids or [])))
                out[key] = (m["status"], m.get("statusReason") or "", tests(m.get("killedBy")), tests(m.get("coveredBy")))
    except FileNotFoundError:
        raise EvidenceError(f"missing report {path}")
    except (ValueError, KeyError, TypeError) as e:
        raise EvidenceError(f"unreadable report {path}: {e}")
    if not out:
        raise EvidenceError(f"no mutants in {path}")
    return out


def compare(fresh, run):
    """(differing, carried, fieldDifferences) of one run against the fresh full run on the same tree."""
    differing = carried = fields = 0
    for key in fresh.keys() | run.keys():
        a, b = fresh.get(key), run.get(key)
        if b is not None and b[1] == CARRIED:
            carried += 1
        if a is None or b is None or a[0] != b[0]:
            differing += 1
        elif a[2:] != b[2:]:
            fields += 1
    return differing, carried, fields


def _carry_shortfall(case, run):
    """True when a required case re-tested something the gate requires to be carried."""
    if case == "rerun-no-change":
        return any(v[1] != CARRIED for v in run.values())
    if case == "test-edit":
        covered = {k[0] for k, v in run.items() if v[1] == COVERING_TEST_CHANGED}
        return any(v[1] != CARRIED for k, v in run.items() if k[0] not in covered)
    return False


def evaluate_case(root, case, role, codes):
    d = root / case
    if not d.is_dir():
        if role == "informational":
            return {"role": role, "reason": "absent"}
        raise EvidenceError(f"missing {role} case {case}")
    runs = sorted(p.name[: -len(".report.json")] for p in d.glob("*.report.json") if p.name != f"{FRESH}.report.json")
    if not runs:
        raise EvidenceError(f"no run report in {case}")
    for run in [FRESH, *runs]:
        code = codes.get(f"{case}/{run}")
        if code != 0:
            raise EvidenceError(f"{case}/{run} exit code {code}")
    fresh = mutants(d / f"{FRESH}.report.json")
    bad_oracle = sorted({v[0] for v in fresh.values()} & UNRELIABLE_ORACLE)
    if bad_oracle:
        raise EvidenceError(f"fresh run of {case} holds {bad_oracle}")
    result = {"role": role, "differing": 0, "carried": 0, "total": len(fresh), "fieldDifferences": 0, "runs": {}}
    shortfall = False
    for run in runs:
        got = mutants(d / f"{run}.report.json")
        differing, carried, fields = compare(fresh, got)
        result["runs"][run] = {"differing": differing, "carried": carried, "total": len(got), "fieldDifferences": fields}
        result["differing"] += differing
        result["carried"] += carried
        result["fieldDifferences"] += fields
        shortfall = shortfall or _carry_shortfall(case, got)
    if role == "precondition" and result["differing"]:
        raise EvidenceError(f"precondition {case} differs from its fresh run in {result['differing']} mutants")
    if result["differing"]:
        result["reason"] = "differs"
    elif role == "required" and result["carried"] == 0:
        result["reason"] = "nothing-carried"
    elif role == "required" and shortfall:
        result["reason"] = "not-carried"
    else:
        result["reason"] = "ok"
    return result


def verdict(root):
    """Writes root/verdict.json and returns the process exit code: 0 go, 1 no-go, 2 error (error wins)."""
    out = {"verdictVersion": VERDICT_VERSION, "toolVersion": None, "verdict": "error", "errors": [], "cases": {}}
    try:
        out["toolVersion"] = (root / "tool-version.txt").read_text(encoding="utf-8").strip() or None
    except OSError:
        pass
    if not out["toolVersion"]:
        out["errors"].append("missing tool-version.txt")
    try:
        codes = json.loads((root / "exit-codes.json").read_text(encoding="utf-8"))
    except (OSError, ValueError) as e:
        codes = {}
        out["errors"].append(f"unreadable exit-codes.json: {e}")
    roles = {**{c: "required" for c in REQUIRED}, **{c: "precondition" for c in PRECONDITION},
             **{c: "informational" for c in INFORMATIONAL}}
    for d in sorted(p.name for p in root.iterdir() if p.is_dir()):
        if d not in roles:
            out["errors"].append(f"unlisted case {d}")
    for case, role in roles.items():
        try:
            out["cases"][case] = evaluate_case(root, case, role, codes)
        except EvidenceError as e:
            out["cases"][case] = {"role": role, "reason": f"error: {e}"}
            # Informational cases provoke Stryker failures on purpose (no master branch, HEAD as target); they are
            # recorded but never decide, so only required and precondition cases turn the verdict into error.
            if role != "informational":
                out["errors"].append(str(e))
    if out["errors"]:
        out["verdict"], code = "error", 2
    elif all(out["cases"][c]["reason"] == "ok" for c in REQUIRED):
        out["verdict"], code = "go", 0
    else:
        out["verdict"], code = "no-go", 1
    path = root / "verdict.json"
    path.write_text(json.dumps(out, indent=2) + "\n", encoding="utf-8")
    print(f"{out['verdict']}: {path}")
    return code


def scrub(path, roots):
    """Rewrites the report at path with every spelling of the scratch root replaced by <work>, in keys and values,
    so checked-in evidence holds no local path (or user name)."""
    pattern = re.compile("|".join(re.escape(r) for r in sorted(filter(None, roots), key=len, reverse=True)), re.I)
    fix = lambda s: pattern.sub("<work>", s)

    def walk(v):
        if isinstance(v, dict):
            return {fix(k): walk(x) for k, x in v.items()}
        if isinstance(v, list):
            return [walk(x) for x in v]
        return fix(v) if isinstance(v, str) else v

    with open(path, encoding="utf-8") as f:
        report = walk(json.load(f))
    with open(path, "w", encoding="utf-8") as f:
        json.dump(report, f)
    return 0


def tool_version(listing, workdir):
    """The dotnet-stryker version from a `dotnet tool list -g` listing (any header language). Exit 2 when the row is
    absent, or when a local tool manifest above workdir could make `dotnet stryker` run a different version."""
    for d in [Path(workdir).resolve(), *Path(workdir).resolve().parents]:
        for m in (d / ".config" / "dotnet-tools.json", d / "dotnet-tools.json"):
            if m.is_file():
                print(f"local tool manifest {m} could shadow the global dotnet-stryker", file=sys.stderr)
                return 2
    with open(listing, encoding="utf-8", errors="replace") as f:
        for line in f:
            cols = line.split()
            if len(cols) >= 2 and cols[0].lower() == "dotnet-stryker":
                print(cols[1])
                return 0
    print("no dotnet-stryker row in the global tool list", file=sys.stderr)
    return 2


def main():
    mode = sys.argv[1]
    if mode == "verdict":
        return verdict(Path(sys.argv[2]))
    if mode == "scrub":
        return scrub(sys.argv[2], sys.argv[3:])
    if mode == "tool-version":
        return tool_version(sys.argv[2], sys.argv[3])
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
