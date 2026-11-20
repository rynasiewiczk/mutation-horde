# Stryker.NET adapter

Runs [Stryker.NET](https://stryker-mutator.io/docs/stryker-net/introduction/) (5.0.0 or newer) for
the mutation controller. Commands: `describe`, `listTargets`, `run`, `cleanup` (see `Program.cs`).

## Behaviour to know

- **Results arrive at the end of the run.** Stryker.NET has no usable live event source, so the
  adapter reads its JSON report after the run and only then emits `planReady` and each
  `mutantTested`. A cancelled run gives no partial results.
- **Build output is restored after every run.** Stryker.NET puts the mutated assembly into each
  referencing test project's `bin/`. `cleanup` (and the end of every `run`) rebuilds the solution
  with node reuse off. A failed rebuild is a warning that does not replace the run's result.
- **Statuses.** CompileError is excluded from the score. In a run filtered to selected tests,
  NoCoverage becomes Ignored ("not covered by the selected tests"). A leftover Pending becomes
  RuntimeError. Ignored keeps Stryker's reason.
- **Microsoft.Testing.Platform test projects** (xUnit v3, TUnit) are not run. A target that only
  MTP projects reach fails the run.

- **Baseline mode (`run --baseline-dir DIR`) stays off: spike verdict NO-GO (2026-11-20).** The adapter code and the
  `${historyDir}` placeholder stay, but `core/src/main/resources/adapters/stryker-net.json` does not pass
  `--baseline-dir`, and it must not. Evidence: `spike/` (fixture, `run_spike.sh`, per-case `spike/evidence/5.0.0/<case>/`
  with `expect.txt` written before each run, the reports, and `*.diff-vs-fresh.txt`). Read against the
  `dotnet-stryker@5.0.0` tag (commit 6e77a34) and confirmed by running 5.0.0. No flag set gives the status of a fresh full run:
  - **The baseline is never reused.** `--with-baseline[:target]` switches on the since filter, which drops every
    mutant of an unchanged file, and `BroadcastMutantFilter` marks each dropped mutant `Ignored` with reason "Removed
    by since filter". A baseline Stryker wrote does not match anyway: the JSON report keys `files` by full path and
    `BaselineMutantFilter` looks them up by relative path (upstream #3725/#3892, open). So an unchanged file comes
    back all `Ignored`, never Killed or Survived. This
    already fails the no-change rerun (8 of 8 mutants differ from the fresh run), as do the dependency edit, the
    uncommitted edit, and the committed edit. The reason text is not "Mutant not changed compared to target commit"
    (master); `statusReason` "Result based on previous run" occurs only on mutants the since filter then keeps
    (NoCoverage in a changed file), so no tool-reused Killed/Survived result appears in a report at all.
  - **The diff is unreliable for source edits.** In the solution-mode fixture the diff provider lists
    `src/Lib/*.cs` as "Changed test file", so an edit to a source file did not re-test it (committed or uncommitted):
    the file's mutants were `Ignored`. A changed non-`.cs` file (csproj, sln) re-tests everything. A test-file edit
    re-tests only mutants whose covering tests are in that file ("One or more covering tests changed"), which was
    correct in the fixture.
  - **A first run is not a full run** (upstream #1803, open). With no baseline, a clean tree and any resolvable target, every mutant is
    `Ignored` and that is saved as the baseline; the next run carries the `Ignored`. A full first run needs a synthetic
    empty-tree commit as the target (the only way found; the log then says "Non-CSharp files in test project were changed").
  - **Target and key.** `--version` must be non-empty (5.0.0: "Project version cannot be empty when baseline is enabled");
    the master "branch name" fallback does not exist. The target is matched as a branch name (substring), a tag, or a
    40-char sha. `HEAD` fails ("No branch or tag or commit found with given target HEAD"); no `master` branch fails the
    same way unless a target is given. A target equal to the branch being worked on diffs its own tip, so committed edits vanish.
  - **Baseline path.** `<output root>/baseline/<current branch>/stryker-report.json` (`-O` as given, not a
    `Baselines/` folder). The key is the branch, not `--version`; `--version` is the key only on a detached HEAD.
    Every run rewrites that one file from its own report, so a `-m` filtered run replaces it with that file only
    (target A, B, A: the second A found nothing). On a detached HEAD with `--version keyA`/`keyB` the files stay
    separate, but the result is still `Ignored`.
  - **Carried statuses.** The source copies any status string (`Enum.Parse`), Timeout and RuntimeError included, and
    sets only status and reason, so `killedBy` is not carried (coveredBy is recomputed). A baseline written from a dirty
    tree is indistinguishable from a clean one. Neither is reachable in practice, since nothing is carried.
  The adapter's `FullRunReason` guards are therefore moot. Reuse for Stryker.NET stays the controller's file-level
  reuse (ADR 0030). Reproduce and re-check: see the next section.
  - **`--test-project` avoids the "Changed test file" fallback** (upstream #4033). Without it, in solution mode `GitDiffProvider` uses
    the project path as the test path; with `--test-project tests/Lib.Tests/Lib.Tests.csproj` a committed `B.cs` edit
    is re-tested (case `source-edit-with-test-project`). Only the dependency-blind carry of `A.cs` still differs.

## Re-checking on a new dotnet-stryker release

Baseline mode is re-decided per release by the spike, not by reading changelogs:

```bash
dotnet tool update -g dotnet-stryker --version X && PYTHON=python ./spike/run_spike.sh
```

- **Needs** git, the .NET SDK, Python and a global `dotnet-stryker`. A local tool manifest above the scratch dir is an
  error, since `dotnet stryker` could then run another version. Takes minutes; run by hand, not in CI.
- **Writes** `spike/evidence/<version>/`, with the version from the `dotnet-stryker` row of `dotnet tool list -g`. An
  existing dir is never overwritten; `EVIDENCE_DIR=dir` writes elsewhere. The last line printed is the verdict path,
  `spike/evidence/<version>/verdict.json`.
- **Exit code** 0 `go`, 1 `no-go`, 2 `error`. The rules are in `spike/summarize.py` (`verdict`):
  - `go` needs every required case to agree per mutant with a fresh full run, and to show results actually carried
    from the baseline.
  - `error` means the evidence cannot decide: a failed run, a missing report, or an unreliable fresh run.
  - Informational cases are recorded and never decide.
- **Expected answer: `no-go`.** Even with both upstream bugs fixed, Stryker's since filter cannot see an edit to a
  dependency of an unchanged file, so `dependency-edit` and `uncommitted-dependency-edit` keep differing. Expect `no-go`
  until Stryker can force a re-test of named files (feature request #4034).
- **A `go` switches nothing on.** It reopens Phase 1 of the closed track `mobile_strykerbaseline_20261119` as a new
  track. Whether per-mutant reuse is acceptable stays the user's decision (ADR 0030).
- **Last checked:** 5.0.0, `no-go` (2026-11-20), frozen in `spike/evidence/5.0.0/`. That dir is the test fixture of
  `tests/test_summarize.py`; commit a new version's dir next to it, never over it.

## Stryker.NET 5.0.0 defaults the adapter keeps

Observed in the spike and not overridden:

| Option | Default |
|---|---|
| `TimeoutRatio` | 2 (a mutant times out after twice its baseline test time) |
| `AdditionalTimeout` | 10000 ms added on top |
| `Concurrency` | half the logical cores, unless the controller passes `${jobs}` |

## Tests

- `dotnet test tests/StrykerNetAdapter.Tests`: unit tests plus the `adapter`-category tests. Those run
  the real Stryker.NET on a copy of `../../spikes/stryker_net/fixture` and are skipped without `dotnet`.
- `./gradlew adapterContractTest` (from `../../ui`): the protocol contract suite over the same fixture.
