# Upstream reports for stryker-mutator/stryker-net

The three Stryker.NET 5.0.0 blockers this spike found, and where each is tracked upstream. Evidence paths are
relative to this `spike/` folder. Re-check per release with `run_spike.sh` (adapter README).

| Blocker | Upstream | Filed by us | Our evidence |
|---|---|---|---|
| A baseline never applies, and unchanged files come back `Ignored` | [#3725](https://github.com/stryker-mutator/stryker-net/issues/3725) / [#3892](https://github.com/stryker-mutator/stryker-net/issues/3892) (open): the report keys `files` by full path, `BaselineMutantFilter` looks up relative paths. [#1803](https://github.com/stryker-mutator/stryker-net/issues/1803) (open): no full first baseline | no (already tracked) | `evidence/5.0.0/rerun-no-change/` (8 of 8 `Ignored`), `evidence/5.0.0/naive-first-run/sha-target-no-baseline.log` |
| Solution mode without `test-projects`: source files read as test files | [#4033](https://github.com/stryker-mutator/stryker-net/issues/4033) (follow-up to closed #2255/#2072) | 2026-11-20 | `evidence/5.0.0/uncommitted-source-edit/`, `dependency-edit/` logs; workaround: `source-edit-with-test-project/` |
| The since filter cannot see an edit to a dependency of an unchanged file | [#4034](https://github.com/stryker-mutator/stryker-net/issues/4034) (feature request: force re-testing named files) | 2026-11-20 | `evidence/5.0.0/dependency-edit/`, `uncommitted-dependency-edit/` |

The texts we posted live on GitHub; this file does not keep copies. When an issue closes, re-run the gate on the
release that carries the fix and record the result in the README's "Last checked" line.
