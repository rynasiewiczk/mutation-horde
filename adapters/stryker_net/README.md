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

- `run --baseline-dir DIR` opts into Stryker.NET's experimental `--with-baseline` (a git-diff `--since` run, not
  the controller's input hashes). The adapter seeds Stryker's `Baselines` output folder from DIR before the run and
  keeps what Stryker wrote after a successful one. It runs in full, without the flag and with a warning, when the
  folder is not a git work tree, the clone is shallow, HEAD is detached or the work tree has uncommitted changes.
  Results Stryker reuses are not counted as reused and are not freshly verified.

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
