# Upstream reports for stryker-mutator/stryker-net

The Stryker.NET 5.0.0 blockers this spike found, and where each is tracked upstream. Evidence paths are relative to
this `spike/` folder and name tracked files; the logs are gitignored. Re-check per release with `run_spike.sh`
(adapter README).

| Blocker | Upstream | Filed by us | Our evidence |
|---|---|---|---|
| The since filter drops every mutant of an unchanged file (`Ignored`, "Removed by since filter"), and a first baseline is saved that way: **the blocker for unchanged files** | [#1803](https://github.com/stryker-mutator/stryker-net/issues/1803) (open) | no (already tracked) | `evidence/5.0.0/rerun-no-change/baseline-run.diff-vs-fresh.txt` (8 of 8 `Ignored`), `evidence/5.0.0/naive-first-run/sha-target-no-baseline.diff-vs-fresh.txt` |
| A baseline Stryker wrote never matches: the report keys `files` by full path, `BaselineMutantFilter` looks up relative paths | [#3725](https://github.com/stryker-mutator/stryker-net/issues/3725) / [#3892](https://github.com/stryker-mutator/stryker-net/issues/3892) (open) | no (already tracked) | not separable in our runs (hidden behind #1803); upstream's re-keyed measurements are in #3725 |
| Filter order (Since, then Baseline): once keys match, a mutant selected because a covering test changed gets its old status back | none of its own; "possibly related" in #3892, measured in #3725 | no | gate cases `test-edit`, `test-weaken` (`stale-carry`) |
| Solution mode without `test-projects`: source files read as test files | [#4033](https://github.com/stryker-mutator/stryker-net/issues/4033) (follow-up to closed #2255/#2072) | 2026-11-20 | `evidence/5.0.0/uncommitted-source-edit/baseline-run.diff-vs-fresh.txt` (B.cs `Ignored`); with `--test-project`: `evidence/5.0.0/source-edit-with-test-project/baseline-run.diff-vs-fresh.txt` (B.cs re-tested) |
| The since filter cannot see an edit to a dependency of an unchanged file | [#4034](https://github.com/stryker-mutator/stryker-net/issues/4034) (feature request: force re-testing named files) | 2026-11-20 | `evidence/5.0.0/dependency-edit/`, `evidence/5.0.0/uncommitted-dependency-edit/` (`expect.txt`, `*.diff-vs-fresh.txt`) |

The texts we posted live on GitHub; this file does not keep copies. When an issue closes, re-run the gate on the
release that carries the fix and update the README's "Last checked" line.
