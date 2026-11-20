"""Flatten a Stryker.NET mutation-report.json (or a baseline stryker-report.json) to a sorted TSV, or diff two TSVs.

    python -I summarize.py tsv REPORT.json > out.tsv
    python -I summarize.py diff FRESH.tsv OTHER.tsv      (exit 1 when any mutant's status differs)
    python -I summarize.py verdict EVIDENCE_DIR          (writes EVIDENCE_DIR/verdict.json; exit 0 go, 1 no-go, 2 error)
    python -I summarize.py scrub REPORT.json ROOT...     (rewrites REPORT.json with each ROOT replaced by <work>)
    python -I summarize.py tool-version LIST.txt WORKDIR (prints dotnet-stryker's version; exit 2 if unknowable)

A mutant is matched across runs by a spike key: file, mutator, start line:column and replacement, never its run-local
id. It is positional (not the controller's stable Mutant key), so it is valid only between runs on the same tree.
killedBy and coveredBy are written as sorted test names so two runs compare although their test ids differ. tsv/diff
key by file basename (for reading); verdict keys by the repo-relative path, so same-named files stay apart.

verdict reads one evidence dir per tool version:
- a dir per case, holding fresh-full.report.json, one or more <run>.report.json, and edited-tests.txt for the cases
  that edit tests;
- exit-codes.json ({"<case>/<run>": code}) and tool-version.txt.

go needs every required case to agree with its fresh run per mutant, coveredBy included, and to show results actually
carried from the baseline: never for a mutant the edited tests cover. Anything the evidence cannot decide is error.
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


VERDICT_VERSION = 2
REQUIRED = ("rerun-no-change", "dependency-edit", "uncommitted-dependency-edit", "uncommitted-source-edit", "test-edit",
            "test-weaken")
PRECONDITION = ("seed-c0",)
INFORMATIONAL = ("naive-first-run", "no-master-default-target", "target-is-current-branch",
                 "baseline-written-from-dirty-tree", "carried-timeout", "target-a-b-a-branch", "target-a-b-a-detached",
                 "source-edit-with-test-project")
# Cases whose edit must flip at least one status against the seed's fresh run, or a stale carry would go unseen.
DISCRIMINATING = ("dependency-edit", "uncommitted-dependency-edit", "test-edit", "test-weaken")
# Cases that edit tests: they list the edited test files in edited-tests.txt.
TEST_EDITS = ("test-edit", "test-weaken")
# Runs on a different tree from their case's fresh run, so a comparison would mean nothing.
NOT_COMPARED = {("baseline-written-from-dirty-tree", "dirty-write")}
FRESH = "fresh-full"
SEED = "seed-c0"
# The only marker Stryker.NET 5.0.0 writes on a result copied from its baseline. If upstream renames it, carried
# reads 0 and the verdict fails safe (nothing-carried / not-carried), never go.
CARRIED = "Result based on previous run"
COVERING_TEST_CHANGED = "One or more covering tests changed"
FINAL = {"Killed", "Survived", "NoCoverage", "Timeout", "CompileError", "RuntimeError", "Ignored"}
UNRELIABLE_ORACLE = {"Timeout", "RuntimeError", "CompileError", "Pending"}


class EvidenceError(Exception):
    pass


class Mutant:
    __slots__ = ("status", "reason", "killed_by", "covered_by", "covering_files")

    def __init__(self, status, reason, killed_by, covered_by, covering_files):
        self.status, self.reason = status, reason
        self.killed_by, self.covered_by, self.covering_files = killed_by, covered_by, covering_files


def _repo_path(file):
    path = file.replace("\\", "/")
    return path.split("/repo/", 1)[1] if "/repo/" in path else path


def mutants(path, root):
    """{spike key: Mutant}. The spike key is the repo-relative path, mutator, start line:column and replacement; it is
    positional, so it only matches across runs on the same tree. Any unreadable, wrong-shaped or empty report, a
    duplicate key or a non-final status is an EvidenceError whose message names the path relative to root."""
    rel = path.relative_to(root).as_posix()
    try:
        with open(path, encoding="utf-8") as f:
            report = json.load(f)
        names, test_file = {}, {}
        for file, d in report.get("testFiles", {}).items():
            for t in d.get("tests", []):
                names[t["id"]], test_file[t["id"]] = t["name"], _repo_path(file)
        out = {}
        for file, data in report["files"].items():
            for m in data["mutants"]:
                loc = m["location"]["start"]
                key = (_repo_path(file), m["mutatorName"], f'{loc["line"]}:{loc["column"]}', m.get("replacement") or "")
                if key in out:
                    raise EvidenceError(f"duplicate mutant {key} in {rel}")
                if m["status"] not in FINAL:
                    raise EvidenceError(f"non-final status {m['status']} in {rel}")
                covered = m.get("coveredBy") or []
                out[key] = Mutant(m["status"], m.get("statusReason") or "",
                                  tuple(sorted(names.get(i, i) for i in (m.get("killedBy") or []))),
                                  tuple(sorted(names.get(i, i) for i in covered)),
                                  frozenset(test_file[i] for i in covered if i in test_file))
    except EvidenceError:
        raise
    except FileNotFoundError:
        raise EvidenceError(f"missing report {rel}")
    except Exception as e:  # any other shape or read problem: the evidence cannot decide
        raise EvidenceError(f"unreadable report {rel}: {type(e).__name__}: {e}")
    if not out:
        raise EvidenceError(f"no mutants in {rel}")
    return out


def compare(fresh, run):
    """Counts of one run against the fresh full run on the same tree."""
    c = {"differing": 0, "carried": 0, "killedByDiffers": 0, "coveredByDiffers": 0, "coveringTestsChanged": 0}
    for key in fresh.keys() | run.keys():
        a, b = fresh.get(key), run.get(key)
        if b is not None and b.reason == CARRIED:
            c["carried"] += 1
        if b is not None and b.reason == COVERING_TEST_CHANGED:
            c["coveringTestsChanged"] += 1
        if a is None or b is None or a.status != b.status:
            c["differing"] += 1
            continue
        c["killedByDiffers"] += a.killed_by != b.killed_by
        c["coveredByDiffers"] += a.covered_by != b.covered_by
    return c


def _edited_tests(d, case):
    try:
        lines = (d / "edited-tests.txt").read_text(encoding="utf-8").splitlines()
    except OSError:
        raise EvidenceError(f"{case} has no edited-tests.txt")
    edited = {line.strip().replace("\\", "/") for line in lines if line.strip()}
    if not edited:
        raise EvidenceError(f"{case} edited-tests.txt is empty")
    return edited


def _carry_problem(case, d, fresh, seed_fresh, run):
    """stale-carry / not-carried for a required case, or None. For the test-editing cases, the mutants the edited
    tests cover (in the case's fresh run or the seed's, so a removed test still counts) must be re-tested and every
    other mutant carried; Stryker's own "covering tests changed" label is not consulted."""
    if case == "rerun-no-change":
        return "not-carried" if any(m.reason != CARRIED for m in run.values()) else None
    if case in TEST_EDITS:
        edited = _edited_tests(d, case)
        must = {k for src in (fresh, seed_fresh or {}) for k, m in src.items() if m.covering_files & edited}
        if any(run[k].reason == CARRIED for k in must if k in run):
            return "stale-carry"
        if any(m.reason != CARRIED for k, m in run.items() if k not in must):
            return "not-carried"
    return None


def _check_seed_baseline(d):
    """The baseline seed-c0 writes is what every other case starts from: it must hold the fresh run's statuses."""
    written = sorted(d.glob("first-run.baseline-after.*.tsv"))
    if len(written) != 1:
        raise EvidenceError(f"{SEED} needs exactly one first-run.baseline-after.*.tsv, found {len(written)}")
    try:
        statuses = [{tuple(r[:4]): r[4] for r in read_tsv(p)} for p in (written[0], d / f"{FRESH}.tsv")]
    except Exception as e:
        raise EvidenceError(f"{SEED} baseline unreadable: {type(e).__name__}: {e}")
    if statuses[0] != statuses[1]:
        raise EvidenceError(f"{SEED} baseline it wrote differs from its fresh run")


def evaluate_case(root, case, role, codes, seed_fresh):
    d = root / case
    if not d.is_dir():
        if role == "informational":
            return {"role": role, "reason": "absent"}
        raise EvidenceError(f"missing {role} case {case}")
    reported = {p.name[: -len(".report.json")] for p in d.glob("*.report.json")} - {FRESH}
    recorded = {k.split("/", 1)[1] for k in codes if k.startswith(f"{case}/")}
    for run in sorted(recorded | reported | {FRESH}):
        code = codes.get(f"{case}/{run}")
        if code != 0:
            raise EvidenceError(f"{case}/{run} exit code {code}")
    if not reported:
        raise EvidenceError(f"no run report in {case}")
    fresh = mutants(d / f"{FRESH}.report.json", root)
    bad_oracle = sorted({m.status for m in fresh.values()} & UNRELIABLE_ORACLE)
    if bad_oracle:
        raise EvidenceError(f"fresh run of {case} holds {bad_oracle}")
    if case in DISCRIMINATING and seed_fresh is not None:
        if not any(seed_fresh[k].status != m.status for k, m in fresh.items() if k in seed_fresh):
            raise EvidenceError(f"{case} not discriminating: its edit flips no status against {SEED}")
    totals = dict.fromkeys(("differing", "carried", "killedByDiffers", "coveredByDiffers", "coveringTestsChanged"), 0)
    result = {"role": role, **totals, "total": len(fresh), "runs": {}}
    problem = None
    for run in sorted(reported):
        if (case, run) in NOT_COMPARED:
            result["runs"][run] = {"compared": False}
            continue
        got = mutants(d / f"{run}.report.json", root)
        counts = compare(fresh, got)
        result["runs"][run] = {**counts, "total": len(got)}
        for k, v in counts.items():
            result[k] += v
        if role == "required":
            problem = problem or _carry_problem(case, d, fresh, seed_fresh, got)
    if role == "precondition":
        if result["differing"]:
            raise EvidenceError(f"precondition {case} differs from its fresh run in {result['differing']} mutants")
        _check_seed_baseline(d)
    if result["differing"]:
        result["reason"] = "differs"
    elif role == "required" and result["coveredByDiffers"]:
        result["reason"] = "coverage-differs"
    elif role == "required" and result["carried"] == 0:
        result["reason"] = "nothing-carried"
    elif role == "required" and problem:
        result["reason"] = problem
    else:
        result["reason"] = "ok"
    return result


def verdict(root):
    """Writes root/verdict.json and returns the process exit code: 0 go, 1 no-go, 2 error (error wins)."""
    if not root.is_dir():
        print(f"error: no evidence dir {root}", file=sys.stderr)
        return 2
    out = {"verdictVersion": VERDICT_VERSION, "toolVersion": None, "verdict": "error", "errors": [], "cases": {}}
    try:
        out["toolVersion"] = (root / "tool-version.txt").read_text(encoding="utf-8").strip() or None
    except OSError:
        pass
    if not out["toolVersion"]:
        out["errors"].append("missing tool-version.txt")
    codes = {}
    try:
        codes = json.loads((root / "exit-codes.json").read_text(encoding="utf-8"))
        if not isinstance(codes, dict) or not all(isinstance(v, int) for v in codes.values()):
            raise ValueError("not an object of integer exit codes")
    except (OSError, ValueError) as e:
        codes = {}
        out["errors"].append(f"unreadable exit-codes.json: {e}")
    roles = {**{c: "precondition" for c in PRECONDITION}, **{c: "required" for c in REQUIRED},
             **{c: "informational" for c in INFORMATIONAL}}
    for d in sorted(p.name for p in root.iterdir() if p.is_dir()):
        if d not in roles:
            out["errors"].append(f"unlisted case {d}")
    seed_fresh = None
    try:
        seed_fresh = mutants(root / SEED / f"{FRESH}.report.json", root)
    except EvidenceError:
        pass  # reported by the seed case itself
    for case, role in roles.items():
        try:
            out["cases"][case] = evaluate_case(root, case, role, codes, seed_fresh)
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
        try:
            return verdict(Path(sys.argv[2]))
        except Exception as e:  # a crash must read as error (2), never as the expected no-go (1)
            print(f"error: verdict crashed: {type(e).__name__}: {e}", file=sys.stderr)
            return 2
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
