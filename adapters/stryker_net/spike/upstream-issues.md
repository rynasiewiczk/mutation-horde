# Upstream reports for stryker-mutator/stryker-net (drafts)

Ready-to-file texts. **Filing is manual:** paste each into a new issue at
https://github.com/stryker-mutator/stryker-net/issues, then record its URL under "Filed" below and in the adapter
README and ADR 0030. Evidence paths are relative to this `spike/` folder; attach or paste the named files.

All three use the same minimal repro, `fixture/`:
- a solution with `src/Lib` (`A.cs`, `B.cs`, `Limits.cs`) and an xunit `tests/Lib.Tests`, net8.0;
- `A.IsBig(x) => x >= Limits.Threshold`, so `A.cs` depends on `Limits.cs`;
- one commit `C0` on branch `main`;
- every run is `dotnet stryker -s Fixture.sln -r json` from the repo root, plus the flags shown.

`run_spike.sh` scripts every case end to end.

Filed:
- Bug 1: _not yet filed_
- Bug 2: _not yet filed_
- Feature request: _not yet filed_

---

## Bug 1: `--with-baseline` never reports a reused result; the since filter overwrites it with `Ignored`

**Version:** dotnet-stryker 5.0.0 (global tool), .NET SDK 10, Windows.

**Expected** (docs, `configuration.md`, "Baseline"): "Any changed source code or unit test results in a reset of the
mutants affected by the change." and "For unchanged mutants the previous result is reused."

**Actual:** with a baseline present and nothing changed, every mutant comes back `Ignored` with reason "Removed by
since filter". None carries its baseline status, Killed or Survived.

**Repro:**
1. Write a full baseline for `C0`. The only way we found was a synthetic empty-tree commit as the target
   (`--with-baseline:<empty-tree-commit> --version v1`); see the related note below.
2. Without changing anything, run `--with-baseline:<C0 sha> --version v1`.

Log of step 2 (evidence `evidence/5.0.0/rerun-no-change/baseline-run.log`):

```
Found baseline report for current branch main
0 files changed
8     mutants got status Ignored.      Reason: Removed by since filter
0     total mutants will be tested
Stryker was unable to calculate a mutation score
```

A fresh run on the same tree gives 6 Killed and 2 Survived. Per-mutant comparison:
`evidence/5.0.0/rerun-no-change/baseline-run.diff-vs-fresh.txt` (8 of 8 differ).

**Cause, as read at tag `dotnet-stryker@5.0.0`:**
- `SinceMutantFilter` drops every mutant of an unchanged file.
- `BroadcastMutantFilter` then marks each dropped mutant `Ignored` / "Removed by since filter".
- That overwrites the status `BaselineMutantFilter` copied from the baseline.
- "Result based on previous run" therefore only appears on mutants the since filter keeps (changed files).

**Related:** with no baseline, a clean tree and a resolvable target, the log says "Now running a complete test to
establish a fresh baseline". Yet all 8 mutants are `Ignored` ("Removed by since filter"), and that is saved as the
baseline. Evidence: `evidence/5.0.0/naive-first-run/sha-target-no-baseline.log`.

---

## Bug 2: solution mode without `--test-project` classifies source files as test files, so source edits are not re-tested

**Version:** dotnet-stryker 5.0.0, solution mode (`-s Fixture.sln`), no `--test-project`.

**Expected:** an edit to `src/Lib/B.cs` (source) is reported as a changed source file, and its mutants are re-tested.

**Actual:**
- The diff provider logs "Changed test file .../src/Lib/B.cs".
- The file's mutants come back `Ignored` ("Removed by since filter").
- This happens for committed and uncommitted edits alike.

Evidence:
- `evidence/5.0.0/uncommitted-source-edit/baseline-run.log`: "Changed test file <work>/.../src/Lib/B.cs".
- `evidence/5.0.0/dependency-edit/baseline-run.log`: "Changed test file <work>/.../src/Lib/Limits.cs".

**Repro:**
1. Seed a baseline for `C0`.
2. Edit `src/Lib/B.cs`, committed or not.
3. Run `--with-baseline:<C0 sha> --version v1`.

**Cause, as read at tag `dotnet-stryker@5.0.0`:** in `GitDiffProvider.ScanDiff`, when no test projects are configured,
the project path is added as the test path. Every changed path under it is then a test file.

**Workaround:** passing `--test-project tests/Lib.Tests/Lib.Tests.csproj` makes the same committed `B.cs` edit log
"Changed file .../src/Lib/B.cs" and re-test its 5 mutants. Evidence:
`evidence/5.0.0/source-edit-with-test-project/baseline-run.log` and `.diff-vs-fresh.txt`. In solution mode the
fallback could use the solution's test projects instead of the project path.

---

## Feature request: force a re-test of named files despite since/baseline

**Problem:** the since filter re-tests a mutant only when its own file, or a covering test file, changed. An edit to a
dependency of an unchanged file is invisible to it, so a reused result can be wrong.

In the fixture, `Limits.Threshold` changes from 10 to 5 and `A.cs` is unchanged:
- In a fresh run, the `A.cs` mutant `x > Limits.Threshold` survives.
- A baseline run would carry its old Killed.

Evidence: `evidence/5.0.0/dependency-edit/expect.txt` and `baseline-run.diff-vs-fresh.txt`, committed and uncommitted
(`uncommitted-dependency-edit`). In 5.0.0 the result shows as `Ignored` because of bug 1; once bug 1 is fixed it
would be a stale Killed.

**Proposal:** an option such as `--force-mutate <glob>` (or a config list). It makes the since/baseline filters treat
the matched files as changed: their mutants are re-tested, and every other file keeps its baseline result.

A caller that knows the import closure, such as a build tool or a CI wrapper, could then keep baseline reuse sound
without falling back to a full run.
