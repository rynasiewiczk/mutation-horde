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

- **Baseline mode (`run --baseline-dir DIR`) is disabled pending a spike.** The adapter code and the
  `${historyDir}` placeholder stay, but `core/src/main/resources/adapters/stryker-net.json` does not pass
  `--baseline-dir`, so no run uses it. Read against the dotnet-stryker 5.0.0 source, it is unsound:
  - `--with-baseline` always switches on Stryker's since filter. It defaults to the `master` branch and fails
    when none exists. Mutants in files unchanged against that target come back `Ignored` ("Mutant not changed
    compared to target commit") whether or not a baseline exists, so a clean run is not a complete run and
    the controller would reuse those `Ignored` results as if tested.
  - Stryker keeps its baseline at `<output>/baseline/<branch>/stryker-report.json`. The adapter seeds and keeps
    `<output>/Baselines/...`, which Stryker never reads, and `run` deletes the output folder first.
  - The report marks results taken from a baseline only through `statusReason` ("Result based on previous
    run"). The adapter does not count them, so a tool-reused file would be recorded as freshly verified.
  A spike against a real dotnet-stryker 5.0.0 run has to settle these before the mode is switched on again.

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

## Mutator selection

With the `mutatorSelection` capability the controller sets `MUTATION_MUTATORS` (`{"include":[...],"exclude":[...]}`, case-insensitive globs over Stryker.NET mutator types such as `String`, `Linq`). Stryker.NET has only an exclude option, so the adapter writes `ignore-mutations` into the generated `-f` config: include becomes every known type not matched, exclude is added on top (exclude wins). An unknown name is a run warning. An include that names no known type selects nothing: every type is ignored, so the run has zero mutants, with a warning. Mutants of an ignored type are dropped from the report (Stryker.NET creates them first and reports them as Ignored, "Removed by mutation type filter"), which is why the descriptor declares `mutatorSelection: "pre-test-filter"`. `ignore-mutations` accepts the type names in any letter case; the adapter writes them PascalCase.
