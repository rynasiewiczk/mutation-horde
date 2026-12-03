# Reuse measurement

Source: `validation/measurement/measure.py`, median of 3 runs, one appended comment line per edit.
Gain = 1 - (reuse run wall time / full run wall time without `--reuse`). A run's wall time includes the tool's own
compile, coverage and build stages whenever the adapter is started at all; when every file is reused the adapter is
not started and the time is the controller's own. The full-run time is the median of every seed run (one per
scenario and repeat). Run to run noise is large: runs of the same command that reuse nothing differ by 30% or
more, so a gain within +-30% is zero. Raw samples are in `results.json`. The numbers describe this synthetic
workspace on one machine, not a typical project.

## pit-maven

Workspace: 501 mutants in 51 files; full run without `--reuse`: 74.3 s; newest history entry after a full run: 64500 bytes.

| Scenario | Reuse run (s) | Gain | Files reused |
|---|---|---|---|
| none | 5.1 | 93% | 51 of 51 |
| leaf | 74.7 | 0% | 0 of 51 |
| hub | 74.6 | 0% | 0 of 51 |
| test | 74.5 | 0% | 0 of 51 |

## stryker-net

Workspace: 650 mutants in 51 files; full run without `--reuse`: 44.4 s; newest history entry after a full run: 77009 bytes.

| Scenario | Reuse run (s) | Gain | Files reused |
|---|---|---|---|
| none | 29.5 | 34% | 50 of 51 |
| leaf | 42.1 | 5% | 0 of 51 |
| hub | 57.7 | -30% | 0 of 51 |
| test | 43.7 | 2% | 0 of 51 |
