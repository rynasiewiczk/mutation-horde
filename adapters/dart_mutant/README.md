# dart_mutant adapter

Mutation Test Runner adapter for [dart_mutant](https://dartmutant.dev/docs/) 0.5.1.
The controller runs it from a workspace's `.mutation-controller.json` (the wizard writes one). Run from the
package root; `bin/adapter.dart` lists its flags.
The layout (`--lib`, `--test-dir`, `--package`, `--exclude`) always comes from the caller.

`bin/describe.dart` is the protocol's `describe` command: it prints the adapter version (a
hash of its own `bin/` and `lib/`), the dart_mutant and Dart SDK versions, the effective
mutator set (`--operators` after `--`, else `all`) and the executables whose change makes
that stale. Progress from `dart run` goes to stderr; stdout is only the JSON document.

What it compensates for (spec decision 12 of track `mobile_mutationcontroller_20261026`):

- **`dart test` only.** dart_mutant ignores `--test-command` and always spawns `dart test`
  ([issue #8](https://github.com/Nimblesite/dart_mutant/issues/8)); on Windows it also can't launch Flutter's
  `dart.bat`. `bin/shim.dart` is compiled to `build/shim/dart(.exe)` and put first on PATH: `dart test` becomes
  `flutter test` on the selected tests, anything else goes to the real SDK's `dart` executable.
- **Unmutated test runs (dart_mutant only).** Each shard runs `flutter test` `MUTATION_BASELINE_RUNS` times (default 2, minimum 1) and
  warns of tests that pass in one run and fail in another; red only if a test fails in every run. Cost, measured on `lib/navigation` with `--jobs 2` (Ryzen 5 1600, 32 GB): the second run adds about 17 to 20 s once per shard (whole run 814 s with 1 baseline, 914 s with 2, within noise of each other).
- **No live events.** The shim snapshots the lib dir at the baseline and diffs it before
  each mutant to find the applied one, then writes `mutantStarted` / `mutantTested`.
  dart_mutant has no mutant list before testing, so an event carries the minimal diff:
  its location and a mutator name `<original> → <replacement>`.
- **Report.** `lib/src/reconcile.dart` matches report mutants to events by file, start and
  replacement in minimal-diff form, gives matched mutants the event's id, location and
  mutator name (dart_mutant's name stays in `description`), adds `files[*].source`, turns
  `\` keys into workspace-relative `/` keys, and reclassifies compile failures (counted as
  Killed by dart_mutant) as CompileError.
- **Orphans.** On a per-mutant timeout dart_mutant kills only the shim; its
  `flutter_tester` runs on and locks native DLLs. Before each mutant the shim kills
  `flutter_tester` processes started after the baseline whose parent is gone (Windows).
- **Shards, not in place.** Each run mutates `--jobs` git worktrees of the repo (default
  `<drive>:/mshards/<repo>` on Windows), synced to the real tree and hash-verified first, one
  dart_mutant per target file from a shared queue. The real tree is never touched, so the
  config declares `mutatesInPlace: false`; a run is refused while another holds the shard
  lock (in the git common dir). There is no `cleanup`. A single-mutant re-run (`MUTATION_RERUN`) is the
  exception: it edits the real tree in place (`mutantRunMutatesInPlace: true`), so the controller journals and
  restores the file.
- **Newer Dart syntax.** dart_mutant's tree-sitter grammar lags the language. A file it rejects gives no
  mutants (`lib/src/no_mutants.dart`), and mutant discovery in a file it warns about may be incomplete.
- **Statuses.** Killed only when the test reporter shows a failed or errored test. A file that
  fails to load where the baseline loaded fine is Killed with a reason. A compile failure is
  CompileError. Other runner failures (a missing asset, a tool failure, a non-zero exit with no
  test events) are RuntimeError, with the last 20 output lines in `statusReason`. A timeout stays
  Timeout.
- **Mutator selection.** With `MUTATION_MUTATORS` (`{"include":[...],"exclude":[...]}`, globs over
  the `<original>→<replacement>` mutator name) the shim drops a non-matching mutant before it is
  tested or reported; exclude wins. The descriptor declares this as `mutatorSelection:
  "pre-test-filter"`: dart_mutant 0.5.1 is a closed binary whose `--operators` takes undocumented
  categories that cannot name one `<original>→<replacement>` diff, so it still generates the
  excluded mutants and the shim drops them afterwards (Stryker.NET declares `pre-test-filter` for the same reason; PIT declares `generation`). An include whose globs match no mutant gives zero mutants. A glob that
  matched no mutant is a run `warning` (unknown name). An unreadable value filters nothing and is a
  `warning`, never a failure.
- **Non-viable warning.** `lib/src/viability.dart` warns per file when more than 25% of its
  mutants are CompileError, naming the mutators behind most of them, and again when more than 25%
  are RuntimeError, since those mutants leave the score's denominator. The threshold is the
  single constant `viabilityThreshold`.
- **Test selection.** `bin/list_targets.dart` is the protocol's `listTargets`: one entry per
  `lib/` file and folder, with the `test/**_test.dart` files that import it directly or
  transitively, traced by the app's related-tests tracer (`tool/related_tests.dart`). A folder
  is the union over its files; a target no test imports gets an empty list. The merged report
  carries the `testFiles` map and each Killed mutant whose test run names failing tests lists them in `killedBy` (a kill by a
  test file that fails to load has none; `classify.dart`, `report_merge.dart`: `coveredBy` is never emitted, since the selected test files all
  run against every mutant), so the report names the killing tests.
- **Import graph.** `bin/list_imports.dart` is the protocol's `listImports`: a JSON object of each `lib/`
  and `test/` file to the in-package files it imports, exports or `part`s (workspace-relative `/`
  paths). The controller hashes each file's import closure from it, so an unchanged file is reused.

```bash
dart pub get && dart test     # unit tests, from this folder
```

The contract test runs real dart_mutant on `lib/navigation/compass_math.dart`:
`cd ../../ui && ./gradlew adapterContractTest`.

## Unmutated test runs (flaky tests)

With `baselineRuns` N >= 2 each shard runs its tests N times first. Comparing the runs is the pure step every adapter shares: it must pass all cases in `adapters/contract/unmutated-run-cases.json`. The unreported single-run case (N = 1) decides by exit code in the worker, outside the combine.
