#!/usr/bin/env python
"""Measures what `--reuse` gains on PIT and Stryker.NET (reuse parity track, Phase 3).

    python validation/measurement/measure.py [--adapter pit-maven|stryker-net] [--repeats 3]
                                                           [--out DIR] [--keep] [--only-generate DIR]

Generates a pinned synthetic workspace per adapter (deterministic, no randomness), then for each of four scenarios
(none, leaf, hub, test) and each repeat: reset the tree, run a full run without --reuse (the seed; its wall time is
the cost of a run without --reuse), apply the edit (one appended comment line), run with --reuse, record wall time
and "Reused N of M files". Writes results.json and RESULTS.md into --out.

Exit codes: 0 every scenario ran and the leaf-edit gain is at least 20%; 1 a leaf-edit gain below 20% (results are
written; open a GitHub issue for the follow-up); 2 setup failure, a failed run, a missing scenario or a workspace below 200
mutants. The three are distinct so a crash never reads as a below-20% result.
"""
import argparse
import json
import os
import re
import shutil
import statistics
import subprocess
import sys
import tempfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
VALIDATION = os.path.dirname(HERE)
MUT = os.path.dirname(VALIDATION)
sys.path.insert(0, VALIDATION)
import check  # noqa: E402

EXIT_OK, EXIT_BELOW, EXIT_FAIL = 0, 1, 2
MIN_MUTANTS = 200
MIN_GAIN = 0.20
SCENARIOS = ["none", "leaf", "hub", "test"]
PACKAGES, CLASSES = 10, 5
DESCRIPTORS = os.path.join(MUT, "core", "src", "main", "resources", "adapters")
ADAPTERS_SRC = os.path.join(MUT, "adapters")
LAUNCHER = os.environ.get("MUTATION_CONTROLLER") or os.path.join(
    MUT, "cli", "build", "install", "mutation-controller", "bin",
    "mutation-controller.bat" if os.name == "nt" else "mutation-controller")


class Failure(Exception):
    pass


def write(root, rel, text):
    path = os.path.join(root, rel)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def copy_from(fixture, root, rels):
    for rel in rels:
        src = os.path.join(fixture, rel)
        dst = os.path.join(root, rel)
        if os.path.isdir(src):
            shutil.copytree(src, dst, ignore=shutil.ignore_patterns("target", ".mutation", "bin", "obj"))
        else:
            os.makedirs(os.path.dirname(dst), exist_ok=True)
            shutil.copy2(src, dst)


def generate_pit(root):
    fx = os.path.join(VALIDATION, "jvm")
    copy_from(fx, root, ["pom.xml", "mvnw", "mvnw.cmd", ".mvn", ".gitignore", ".mutation-controller.json"])
    write(root, ".mutation-controller.local.json", read(os.path.join(fx, "wizard-local.json")))
    write(root, "src/main/java/shop/hub/Core.java",
          "package shop.hub;\n\npublic final class Core {\n  private Core() {}\n\n  public static int base() {\n    return 3;\n  }\n}\n")
    for p in range(PACKAGES):
        for c in range(CLASSES):
            pkg = f"shop.m{p:02d}"; d = pkg.replace(".", "/")
            write(root, f"src/main/java/{d}/K{c}.java",
                  f"package {pkg};\n\nimport shop.hub.Core;\n\npublic final class K{c} {{\n  private K{c}() {{}}\n\n"
                  f"  public static int f(int x) {{\n    if (x > {10 + c}) {{\n      return x * 2 + Core.base();\n    }}\n"
                  f"    int y = x - {c + 1};\n    return y < 0 ? -y : y;\n  }}\n}}\n")
            write(root, f"src/test/java/{d}/K{c}Test.java",
                  f"package {pkg};\n\nimport static org.junit.jupiter.api.Assertions.assertEquals;\n\n"
                  f"import org.junit.jupiter.api.Test;\n\nclass K{c}Test {{\n  @Test\n  void f() {{\n"
                  f"    assertEquals({(40 + c) * 2 + 3}, K{c}.f({40 + c}));\n    assertEquals({c + 2}, K{c}.f(0) + 1);\n"
                  f"    assertEquals({abs(7 - c - 1)}, K{c}.f(7));\n  }}\n}}\n")
    return {"leaf": "src/main/java/shop/m05/K3.java", "hub": "src/main/java/shop/hub/Core.java",
            "test": "src/test/java/shop/m05/K3Test.java", "comment": "// edit"}


def generate_dotnet(root):
    """One source project and one test project. The sources sit one folder below the project: a target equal to the
    project folder itself is rejected by the adapter ("is not in a C# source project")."""
    fx = os.path.join(VALIDATION, "dotnet")
    copy_from(fx, root, [".config", ".gitignore", ".mutation-controller.json", "Shop.sln"])
    write(root, ".mutation-controller.local.json", read(os.path.join(fx, "wizard-local.json")))
    copy_from(fx, root, ["src/Shop/Shop.csproj", "tests/Shop.Tests/Shop.Tests.csproj"])
    write(root, "src/Shop/Src/Hub/Core.cs",
          "namespace Shop.Hub;\n\npublic static class Core\n{\n    public static int Base() => 3;\n}\n")
    for p in range(PACKAGES):
        name = f"M{p:02d}"
        for c in range(CLASSES):
            write(root, f"src/Shop/Src/{name}/K{c}.cs",
                  f"namespace Shop.{name};\n\npublic static class K{c}\n{{\n    public static int F(int x)\n    {{\n"
                  f"        if (x > {10 + c})\n        {{\n            return x * 2 + Shop.Hub.Core.Base();\n        }}\n"
                  f"        int y = x - {c + 1};\n        return y < 0 ? -y : y;\n    }}\n}}\n")
            write(root, f"tests/Shop.Tests/{name}/K{c}Tests.cs",
                  f"using Xunit;\n\nnamespace Shop.{name}.Tests;\n\npublic class K{c}Tests\n{{\n    [Fact]\n    public void F()\n    {{\n"
                  f"        Assert.Equal({(40 + c) * 2 + 3}, K{c}.F({40 + c}));\n        Assert.Equal({c + 2}, K{c}.F(0) + 1);\n"
                  f"        Assert.Equal({abs(7 - c - 1)}, K{c}.F(7));\n    }}\n}}\n")
    return {"leaf": "src/Shop/Src/M05/K3.cs", "hub": "src/Shop/Src/Hub/Core.cs", "test": "tests/Shop.Tests/M05/K3Tests.cs",
            "comment": "// edit"}


GENERATORS = {"pit-maven": (generate_pit, "src/main/java"), "stryker-net": (generate_dotnet, "src/Shop/Src")}


def sh(argv, cwd):
    done = subprocess.run(argv, cwd=cwd, capture_output=True, text=True, encoding="utf-8", errors="replace",
                          stdin=subprocess.DEVNULL)
    if done.returncode != 0:
        raise Failure(f"{' '.join(argv)} exited {done.returncode}\n{done.stdout[-2000:]}\n{done.stderr[-2000:]}")
    return done


def prepare(adapter, root, info):
    sh(["git", "init", "-q"], root)
    sh(["git", "config", "user.email", "measure@example.invalid"], root)
    sh(["git", "config", "user.name", "measure"], root)
    with open(os.path.join(root, ".git", "info", "exclude"), "a") as f:
        f.write(".mutation/\n.mutation-controller.local.json\n")
    check.extract_adapter(adapter, root, DESCRIPTORS, ADAPTERS_SRC)
    for cmd in check.setup_commands(adapter, root, DESCRIPTORS):
        sh(cmd, root)
    sh(["git", "add", "-A"], root)
    sh(["git", "commit", "-q", "-m", "workspace"], root)


def run_once(root, target, reuse, report):
    argv = [LAUNCHER, "run", "--workspace", "shop", "--target", target, "--report-out", report]
    if reuse:
        argv.append("--reuse")
    t0 = time.perf_counter()
    done = subprocess.run(argv, cwd=root, capture_output=True, text=True, encoding="utf-8", errors="replace",
                          stdin=subprocess.DEVNULL)
    wall = time.perf_counter() - t0
    if done.returncode != 0:
        raise Failure(f"run exited {done.returncode}\n{done.stdout[-3000:]}\n{done.stderr[-3000:]}")
    return wall, done.stdout + done.stderr


def mutants_in(report):
    with open(report, encoding="utf-8") as f:
        data = json.load(f)
    return sum(len(file.get("mutants", [])) for file in data.get("files", {}).values())


def entry_bytes(root):
    """Size of the newest history entry (`<run>.json.entry.json` beside the stored report)."""
    found = [os.path.join(b, f) for b, _d, fs in os.walk(root) if ".mutation" not in b.split(os.sep) for f in fs
             if f.endswith(".entry.json")]
    return os.path.getsize(max(found, key=os.path.getmtime)) if found else 0


def reset(root):
    sh(["git", "checkout", "-q", "--", "."], root)
    sh(["git", "clean", "-fdq"], root)


def edit(root, info, scenario):
    if scenario == "none":
        return
    with open(os.path.join(root, info[scenario]), "a", encoding="utf-8", newline="\n") as f:
        f.write(info["comment"] + "\n")


def measure(adapter, repeats, workdir):
    gen, target = GENERATORS[adapter]
    root = os.path.join(workdir, adapter)
    os.makedirs(root)
    info = gen(root)
    if adapter == "stryker-net":
        # The adapter turns a folder target into one `--mutate` glob equal to the folder, which matches no file, so the
        # run names every source file.
        base = os.path.join(root, target)
        target = ",".join(sorted(os.path.relpath(os.path.join(b, f), root).replace(os.sep, "/")
                                 for b, _d, fs in os.walk(base) for f in fs if f.endswith(".cs")))
    prepare(adapter, root, info)
    rows = {s: [] for s in SCENARIOS}
    seeds, mutants, history = [], 0, 0
    seed_report = os.path.join(workdir, f"{adapter}-seed.json")
    for s in SCENARIOS:
        for i in range(repeats):
            reset(root)
            seed_wall, _ = run_once(root, target, False, seed_report)
            seeds.append(seed_wall)
            mutants = mutants_in(seed_report)
            history = entry_bytes(root)
            edit(root, info, s)
            wall, out = run_once(root, target, True, os.path.join(workdir, f"{adapter}-reuse.json"))
            m = re.search(r"Reused (\d+) of (\d+) files", out)
            if not m:
                raise Failure(f"{adapter} {s} run {i + 1}: no 'Reused N of M files' line in the output:\n{out[-1500:]}")
            rows[s].append({"wall": wall, "seed": seed_wall, "reused": int(m.group(1)), "files": int(m.group(2))})
            print(f"{adapter} {s} #{i + 1}: seed {seed_wall:.1f}s reuse {wall:.1f}s reused {m.group(1)}/{m.group(2)}", flush=True)
    if mutants < MIN_MUTANTS:
        raise Failure(f"{adapter}: workspace has {mutants} mutants, below the required {MIN_MUTANTS}")
    full = statistics.median(seeds)
    result = {"adapter": adapter, "mutants": mutants, "files": rows["none"][0]["files"], "fullRunSeconds": round(full, 1),
              "historyBytes": history, "seedSamples": [round(x, 1) for x in seeds], "scenarios": {}}
    for s in SCENARIOS:
        wall = statistics.median(r["wall"] for r in rows[s])
        result["scenarios"][s] = {"reuseSeconds": round(wall, 1), "gain": round(1 - wall / full, 3),
                                  "reusedFiles": statistics.median(r["reused"] for r in rows[s]),
                                  "files": rows[s][0]["files"],
                                  "samples": [{"reuse": round(r["wall"], 1), "seed": round(r["seed"], 1)} for r in rows[s]]}
    return result


def render(results, repeats):
    lines = ["# Reuse measurement", "",
             f"Source: `validation/measurement/measure.py`, median of {repeats} runs, one appended comment line per edit.",
             "Gain = 1 - (reuse run wall time / full run wall time without `--reuse`). A run's wall time includes the tool's own",
             "compile, coverage and build stages whenever the adapter is started at all; when every file is reused the adapter is",
             "not started and the time is the controller's own. The full-run time is the median of every seed run (one per",
             "scenario and repeat). Run to run noise is large: runs of the same command that reuse nothing differ by 30% or",
             "more, so a gain within +-30% is zero. Raw samples are in `results.json`. The numbers describe this synthetic",
             "workspace on one machine, not a typical project.", ""]
    for r in results:
        lines += [f"## {r['adapter']}", "",
                  f"Workspace: {r['mutants']} mutants in {r['files']} files; full run without `--reuse`: {r['fullRunSeconds']} s; "
                  f"newest history entry after a full run: {r['historyBytes']} bytes.", "",
                  "| Scenario | Reuse run (s) | Gain | Files reused |", "|---|---|---|---|"]
        for s in SCENARIOS:
            v = r["scenarios"][s]
            lines.append(f"| {s} | {v['reuseSeconds']} | {round(v['gain'] * 100):d}% | {v['reusedFiles']:.0f} of {v['files']} |")
        lines.append("")
    return "\n".join(lines)


def save(out, fresh, repeats):
    """Writes results.json and RESULTS.md, keeping rows of adapters this run did not measure."""
    os.makedirs(out, exist_ok=True)
    path = os.path.join(out, "results.json")
    old = json.loads(read(path)) if os.path.exists(path) else []
    merged = {r["adapter"]: r for r in old}
    merged.update({r["adapter"]: r for r in fresh})
    rows = [merged[k] for k in GENERATORS if k in merged]
    for r in rows:
        missing = [x for x in SCENARIOS if x not in r.get("scenarios", {})]
        if missing:
            raise Failure(f"{r['adapter']}: scenario missing from the results: {', '.join(missing)}")
    with open(path, "w", encoding="utf-8") as f:
        json.dump(rows, f, indent=2)
    with open(os.path.join(out, "RESULTS.md"), "w", encoding="utf-8") as f:
        f.write(render(rows, repeats))


def main(argv):
    ap = argparse.ArgumentParser()
    ap.add_argument("--adapter", choices=list(GENERATORS))
    ap.add_argument("--repeats", type=int, default=3)
    ap.add_argument("--out", default=HERE)
    ap.add_argument("--keep", action="store_true")
    ap.add_argument("--only-generate", metavar="DIR")
    a = ap.parse_args(argv)
    adapters = [a.adapter] if a.adapter else list(GENERATORS)
    if a.only_generate:
        for ad in adapters:
            GENERATORS[ad][0](os.path.join(a.only_generate, ad))
        return EXIT_OK
    if not os.path.isfile(LAUNCHER):
        print(f"launcher not found: {LAUNCHER}", file=sys.stderr)
        return EXIT_FAIL
    workdir = tempfile.mkdtemp(prefix="meas")
    try:
        results = []
        for ad in adapters:
            results.append(measure(ad, a.repeats, workdir))
            save(a.out, results, a.repeats)
    except Exception as e:  # any crash is EXIT_FAIL, never the below-20% code Python uses for an uncaught exception
        print(f"measurement failed: {type(e).__name__}: {e}", file=sys.stderr)
        return EXIT_FAIL
    finally:
        if a.keep:
            print(f"scratch kept: {workdir}", file=sys.stderr)
        else:
            shutil.rmtree(workdir, ignore_errors=True)
    below = [r["adapter"] for r in results if r["scenarios"]["leaf"]["gain"] < MIN_GAIN]
    for ad in below:
        print(f"leaf-edit gain below {MIN_GAIN:.0%} on {ad}: open a GitHub issue for the follow-up", file=sys.stderr)
    return EXIT_BELOW if below else EXIT_OK


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
