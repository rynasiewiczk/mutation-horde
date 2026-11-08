# Mutation testing (dart_mutant)

[dart_mutant](https://dartmutant.dev/docs/) v0.5.1 can't test this app as shipped:
it ignores `--test-command` and always spawns `dart test`
([issue #8](https://github.com/Nimblesite/dart_mutant/issues/8)). On Windows it also
can't launch Flutter's `dart.bat`. The adapter in
[`adapters/dart_mutant/`](adapters/dart_mutant/README.md) works around both with a
compiled `dart` stand-in, and turns each run into live protocol events, a reconciled
report and a HISTORY.md row.

Run everything from `mobile/app` through `tool/mutation/run.sh`, which calls that
adapter. Anything after `--` goes to dart_mutant, e.g. `-- --sample 20` for a quick
check or `-- --dry-run` to count mutants.

To drive this from Android Studio instead, build and install the plugin in
[`ui/`](ui/README.md).

dart_mutant ignores `--glob` and runs tests from `--path`, so the finest scope is a
folder. Each mutant runs only the tests `tool/related_tests.dart` selects for the
scoped files (every test that imports them, directly or transitively), not the whole
suite.

## Adapters

The plugin's configuration wizard bundles these reference adapters and extracts the chosen one
into `.mutation/adapters/<adapter>/`.

| Adapter | Language | Wizard descriptor(s) | Results |
|---|---|---|---|
| [`dart_mutant`](adapters/dart_mutant/README.md) | Dart / Flutter | `dart_mutant` | live, per mutant |
| `pit` | Java (Gradle, Maven) | `pit-gradle`, `pit-maven` | live, per mutant |
| [`stryker_net`](adapters/stryker_net/README.md) | C# (Stryker.NET 5.0.0+) | `stryker-net` | at end of run; a cancelled run gives no partial results |

Stryker.NET has no usable live event source, so the C# adapter reads the final report and only
then emits each mutant. The wizard adds `StrykerOutput/` to `.gitignore` for hand-run
`dotnet stryker`.

## A folder

```bash
tool/mutation/run.sh path lib/comparison                 # the folder and its nested folders
tool/mutation/run.sh path lib --no-recursive             # the folder's own files only
tool/mutation/run.sh path lib/authoring -- --sample 50
```

Nested folders are included by default; `--no-recursive` excludes them. The folder
must be `lib/` or under it.

## Changed files

```bash
tool/mutation/run.sh changed            # lib/ files changed vs HEAD, plus untracked
tool/mutation/run.sh changed --staged   # staged files only
```

Each folder holding a changed file gets one run of its own files (nested folders
excluded). That run mutates every file in the folder but picks tests only for the
*changed* ones, so survivors in unchanged siblings may be false. Read only the
changed files' rows.

## Options

These go before `--` and work in both modes. Leaving them out keeps the defaults.

| Flag | Default | Effect |
|---|---|---|
| `--tests 'a_test.dart;b_test.dart'` | import tracing | Run these test files per mutant instead of the ones `related_tests.dart` picks. The log line shows `(--tests)`. |
| `--history FILE` | `tool/mutation/HISTORY.md` | Where the run's row is appended. |
| `--reports-dir DIR` | `mutation-reports/runs` | Where each run's JSON report is kept. |
| `--timeout SECS` | `120` | Per-mutant test timeout passed to dart_mutant. |

```bash
tool/mutation/run.sh path lib/navigation --tests 'test/navigation/compass_math_test.dart' -- --sample 5
```

`tool/mutation/run_test.sh` checks these flags (one real `--sample 1` run, about half a
minute).

## History

Every run except `--dry-run` appends a row to [`HISTORY.md`](HISTORY.md) (created on
first run, committed): when, which folder, nested or not, the commit (`+dirty` if the
folder had uncommitted changes), test-file count, mutant counts, score, extra args,
and whether dart_mutant failed. A `--sample` run is marked by its extra args, so
partial runs aren't mistaken for full coverage.

Each such run also keeps dart_mutant's Stryker-format JSON report as
`<reports-dir>/<utc-timestamp>_<folder>.json` (e.g. `20261026T140512Z_lib_navigation.json`).
Every run is kept; the directory is gitignored.

## Manual runs

Put the shim first on PATH for that one command only. Leaving it on PATH redirects
your own `dart test` calls too.

```bash
PATH="$PWD/tool/mutation/bin:$PATH" DART_MUTANT_TESTS="test/a_test.dart;test/b_test.dart" \
  dart_mutant --path lib/some_dir -j 1
```

With `DART_MUTANT_TESTS` unset, the whole suite runs per mutant. That's far too slow
for the full 6.5k mutants.

## Caveats

- dart_mutant mutates files in place, so use `-j 1`. Parallel jobs on one tree can
  collide.
- The tree-sitter "syntax errors" warnings come from dart_mutant's Dart grammar,
  which lags newer syntax. Mutant discovery in those files may be incomplete.
