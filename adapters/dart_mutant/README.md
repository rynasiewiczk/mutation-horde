# dart_mutant adapter

Mutation Test Runner adapter for [dart_mutant](https://dartmutant.dev/docs/) 0.5.1.
`mobile/app/.mutation-controller.json` runs it for the controller; `tool/mutation/run.sh`
runs it from the terminal. Run from the package root; `bin/adapter.dart` lists its flags.
The layout (`--lib`, `--test-dir`, `--package`, `--exclude`) always comes from the caller.

`bin/describe.dart` is the protocol's `describe` command: it prints the adapter version (a
hash of its own `bin/` and `lib/`), the dart_mutant and Dart SDK versions, the effective
mutator set (`--operators` after `--`, else `all`) and the executables whose change makes
that stale. Progress from `dart run` goes to stderr; stdout is only the JSON document.

What it compensates for (spec decision 12 of track `mobile_mutationcontroller_20261026`):

- **`dart test` only.** dart_mutant ignores `--test-command`. `bin/shim.dart` is compiled
  to `build/shim/dart(.exe)` and put first on PATH: `dart test` becomes `flutter test` on
  the selected tests, anything else goes to the real SDK.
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
  lock (in the git common dir). There is no `cleanup`.

```bash
dart pub get && dart test     # unit tests, from this folder
```

The contract test runs real dart_mutant on `lib/navigation/compass_math.dart`:
`cd ../../ui && ./gradlew adapterContractTest`.
