# Reuse measurement

Source: `validation/measurement/measure.py`, median of 3 runs, one appended comment line per edit.
Gain = 1 - (reuse run wall time / full run wall time without `--reuse`). A run's wall time includes the tool's own
compile, coverage and build stages, which reuse does not skip.

## pit-maven

Workspace: 501 mutants in 51 files; full run without `--reuse`: 74.3 s; newest history entry after a full run: 64500 bytes.

| Scenario | Reuse run (s) | Gain | Files reused |
|---|---|---|---|
| none | 5.1 | 93% | 51 of 51 |
| leaf | 74.7 | -0% | 0 of 51 |
| hub | 74.6 | -0% | 0 of 51 |
| test | 74.5 | -0% | 0 of 51 |

## stryker-net

Workspace: 650 mutants in 51 files; full run without `--reuse`: 44.4 s; newest history entry after a full run: 77009 bytes.

| Scenario | Reuse run (s) | Gain | Files reused |
|---|---|---|---|
| none | 29.5 | 34% | 50 of 51 |
| leaf | 42.1 | 5% | 0 of 51 |
| hub | 57.7 | -30% | 0 of 51 |
| test | 43.7 | 2% | 0 of 51 |
