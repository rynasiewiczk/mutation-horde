# Mutation Horde

A mutation testing controller for JetBrains IDEs and CI. It drives existing mutation tools through
**adapters** that speak one protocol, records every run in a per-workspace history, and shows the results
in the IDE's **Mutation Explorer** tool window or gates a build from the command line.

- IDE plugin: **Mutation Horde**, any JetBrains IDE on platform
  253 (2025.3) or newer, Android Studio included. Version `1.0.0` (`ui/gradle.properties`); not yet on the
  Marketplace, installed from disk.
- CLI: `mutation-controller`, a headless front-end for CI.
- License: Apache-2.0.

Vocabulary (Workspace, Adapter, Outdated, Diff run, Ratchet, ...) is defined in [`CONTEXT.md`](CONTEXT.md).
Writing a new adapter: [`docs/adapter-authoring.md`](docs/adapter-authoring.md).

## Repository layout

| Path | What |
|---|---|
| `core/` | The headless controller: config, protocol, run preparation, history, reuse, staleness, wizard logic. No IntelliJ dependency. |
| `cli/` | `mutation-controller` launcher (`run`, `export-html`). Depends on `core` only. |
| `ui/` | The IntelliJ plugin: Mutation Explorer, Mutation Settings, Configuration wizard, run configurations. Depends on `core`. |
| `adapters/` | Reference adapters bundled into the plugin (`dart_mutant`, `pit`, `stryker_net`, `strykerjs`) and the shared contract cases (`contract/`). |
| `buildSrc/` | `AdapterBundle`: packs the adapters into the plugin's resources. |
| `validation/` | One fixture per adapter (Dart, Maven PIT, .NET) and a driver that checks controller behaviour against recorded oracles. |
| `docs/` | `adapter-authoring.md`, kept in step with the code by `AdapterAuthoringGuideTest`; the design record in `adr/`. |

The design decisions cited as "ADR 00xx" in code and docs are in [`docs/adr/`](docs/adr/):
[0001 controller](docs/adr/0001-mutation-testing-controller.md),
[0002 core/cli/ui split](docs/adr/0002-mutation-controller-headless-cli.md),
[0003 file-level reuse](docs/adr/0003-mutation-file-level-reuse.md),
[0004 partial runs and ratchet comparability](docs/adr/0004-mutation-partial-runs-and-ratchet-comparability.md),
[0005 contract compatibility](docs/adr/0005-mutation-contract-compatibility.md),
[0006 configVersion 2 marker description](docs/adr/0006-mutation-config-version-2-inline-marker-description.md),
[0007 IDE tests](docs/adr/0007-ide-integration-tests-starter-driver.md).

## Build and test

Requires a JDK 21 (Gradle auto-detects it; no machine path is configured).

```bash
./gradlew test               # unit tests of core, cli and ui
./gradlew :ui:buildPlugin    # plugin zip in ui/build/distributions/
./gradlew :cli:installDist   # CLI launcher in cli/build/install/mutation-controller/bin/
```

- The Dart adapter's reuse tests need `dart pub get` in `adapters/dart_mutant` first; they skip with a
  message otherwise.
- Local builds get the version `<pluginVersion>-dev.<shortsha>`; a release passes its tag as `-PreleaseTag=vX.Y.Z`
  (`vX.Y.Z-beta.N` publishes to the `beta` channel).

## Getting started

1. Install **Mutation Horde** from *Settings > Plugins > Marketplace* (no restart needed). To try a local build
   instead: `./gradlew :ui:buildPlugin`, then *Settings > Plugins >* gear icon *> Install Plugin from Disk...* and pick
   the zip from `ui/build/distributions/`.
2. Choose *Tools > Set Up Mutation Testing...* (or the Mutation Explorer's first-run link) to start the Configuration
   wizard. It detects workspaces, checks prerequisites, extracts the chosen adapter into
   `.mutation/adapters/<adapter>/` and writes `.mutation-controller.json` (committed) and
   `.mutation-controller.local.json` (gitignored, machine paths and `jobs`).
3. In the Project view, right-click a source file or folder and choose *Run 'Mutate <path>'*, or select it in the
   **Mutation Explorer** and click *Run*. Results fill the Run
   window, survivors are highlighted in the editor, and the **Mutation Explorer** tool window (right) shows the score
   per folder.

Settings live under *Settings > Tools > Mutation Settings*.

Every configuration key is listed in the [configuration reference](docs/config-reference.md), generated from the
config schema.

## Requirements

- An IntelliJ-based IDE 2025.3 or newer. By language: Java/Kotlin and Dart/Flutter in IntelliJ IDEA or Android Studio;
  JavaScript/TypeScript in WebStorm or IntelliJ IDEA Ultimate; C# in Rider (scores in the Mutation Explorer).
- Java/Kotlin: PIT 1.30.x, with Gradle or Maven >= 3.9.
- Dart/Flutter: dart_mutant 0.5.1 with Flutter.
- C#: Stryker.NET 5.x with .NET SDK 10 or newer.
- JavaScript/TypeScript: StrykerJS 10.x installed in the project, Node >= 22, plus a vitest, jest or mocha runner
  plugin for per-test data.
- Tested on Windows, Linux and macOS (Apple silicon).

## Privacy

The plugin sends no telemetry and makes no network calls of its own. The build tools it runs (Gradle, Maven, npm,
dotnet, dart) may download dependencies as they always do.

## Beta channel

Risky releases (a protocol bump, a new adapter, a major) go first to the `beta` channel. To try one, add this
plugin's beta repository, `https://plugins.jetbrains.com/plugins/beta/<plugin id>` (the numeric id in the plugin's
Marketplace page URL), under *Settings > Plugins >* gear icon *> Manage Plugin Repositories...* and update. While
that repository is added the IDE follows the beta channel only and does not offer stable updates, and a stable release
is published to the Stable channel only. **So once the stable release with the fix ships, remove that repository
again** to get back on the Stable channel. Releases are listed in [`CHANGELOG.md`](CHANGELOG.md).

## Adapters

The plugin's configuration wizard bundles these reference adapters and extracts the chosen one
into `.mutation/adapters/<adapter>/`.

| Adapter | Language | Wizard descriptor(s) | Results |
|---|---|---|---|
| [`dart_mutant`](adapters/dart_mutant/README.md) | Dart / Flutter | `dart_mutant` | live, per mutant |
| [`pit`](adapters/pit/README.md) | Java, Kotlin (Gradle, Maven) | `pit-gradle`, `pit-maven` | live, per mutant |
| [`stryker_net`](adapters/stryker_net/README.md) | C# (Stryker.NET 5.0.0+) | `stryker-net` | at end of run; a cancelled run gives no partial results |
| [`strykerjs`](adapters/strykerjs/README.md) | JavaScript / TypeScript (StrykerJS 10.1.1) | `strykerjs-js`, `strykerjs-ts` | live, per mutant (a reporter plugin; no per-mutant start event) |

Stryker.NET has no usable live event source by default, so the C# adapter reads the final report and only
then emits each mutant (live events are opt-in, see `CONTEXT.md`). The wizard adds `StrykerOutput/` to
`.gitignore` for hand-run `dotnet stryker`.

dart_mutant (v0.5.1) ignores `--test-command` and always spawns `dart test`
([issue #8](https://github.com/Nimblesite/dart_mutant/issues/8)); on Windows it also can't launch Flutter's
`dart.bat`. The Dart adapter works around both with a compiled `dart` stand-in. It mutates files in place, so
use one job per tree; its tree-sitter grammar lags newer Dart syntax, so mutant discovery in files it warns
about may be incomplete.

## Ignoring mutants

Some mutants are not worth killing (a log line, a `dispose()` call with no observable effect).
Ignore them, with a reason, instead of letting them drag the score. An ignored mutant is not
tested. It reports as `Ignored`, with the reason and the rule or marker that matched, and it
counts in `Mutants` but never in the score.

**Rules file:** `mutation-ignore.json` in the workspace root. Each rule has
`path` (a glob) **or** `call` (a method pattern), optional `mutators`, and a required `reason`:

```json
{
  "rules": [
    { "path": "lib/l10n/**", "reason": "generated translations" },
    { "call": "*.dispose", "mutators": ["*→"], "reason": "dispose has no observable effect" }
  ]
}
```

- `call`: `dispose` matches the method on any target, or on none. `*.dispose` needs a target. It
  covers every mutant inside the innermost expression statement, return statement or arrow body
  that calls it, never a whole block, `if`, `for` or `while`.
- `mutators`: globs over the diff text `original→replacement`, widened to whole tokens, e.g.
  `<→<=`, `true→false`, `*→` (any deletion). Empty means any mutant.

**Inline marker:** a comment on its own line covers the next code line:

```dart
// mutation-ignore next-line <→<= : boundary is irrelevant here
return a < b;
```

The mutator list is optional (`// mutation-ignore next-line : reason`). A mutant is covered when
its edit starts on that line. Stacked markers all apply to the next code line, and the first one
listed wins. A marker inside a string or block comment, or after code on the same line, is not a
marker. In the Mutation Explorer, right-click a survivor and choose **Ignore…** to insert one.

A rule or marker without a reason is invalid: the run warns and does not apply it. Each run also
warns about every **stale ignore**, one that matched no mutant in the files it covered. Warnings
never fail a run. They show in the run console and under the Explorer's Survivors pane. Editing
the rules file marks results outdated.

**Audit run:** the Explorer's **Audit Ignores** button runs the selection with every ignored mutant
tested. A mutant that is killed even though an ignore covers it gets the reason
`ignore <source> no longer needed`. One that survives keeps `Survived`, with
`ignore <source> still needed`. The Survivors pane lists the ignores that are no longer needed.
An audit run never becomes the shown score. It does not count for staleness or run-to-run
changes, and its HISTORY.md row says `yes` in the Audit column (rows written before the column carry `[audit]` in Extra args). The controller asks for audit
mode with `MUTATION_AUDIT=1`, and only for adapters with the `audit` capability.

## Validation against the real tools

`validation/` holds one fixture per adapter (Dart, Maven PIT, .NET) and a driver that checks the controller's behaviour against
recorded oracles; see `validation/README.md`. Run it with `./gradlew validationTest` (`-PvalidationArgs="--adapter dart_mutant"`
to pick one; on Windows set `VALIDATE_BASH` to Git Bash). It is not part of `check` or `test` and takes minutes per adapter.

## IDE integration tests

`./gradlew :ui:testUi` starts a real IntelliJ IDEA (2025.3) with the zip from `buildPlugin` installed and drives it
with Starter + Driver (ADR 0007). Scenarios live in `ui/src/testUi/`, each on a fresh fixture copy in a temp
directory whose path holds a space. It is not part of `check` or `test`. The first run downloads the IDE (several GB, cached
in `out/` at the repository root, git-ignored). The IDE and Starter version is set once, in `ui/build.gradle.kts`
(`integrationIdeVersion`, shared with the compile target).

- `-PtestUiIdeVersion=<release>` starts another IntelliJ IDEA release (CI runs 2025.3 and the newest).
- `-PtestUiShard=<n>` runs only shard n of `ui/src/testUi/shards.properties`, as each CI job does. A new scenario class
  goes into exactly one shard; a sharded run fails otherwise.
- `-PintegrationIde=WS` (WebStorm) or `RD` (Rider) runs the smoke scenario on your own licensed IDE, locally only:
  set `MUTATION_IT_LICENSE` to the path of your licence key file, and add `-PintegrationIdePath=<install dir>` to use
  an installed IDE instead of a download. Without the licence `checkIntegrationIde` fails before any scenario starts.
  Never commit or print the key.

## CI

`mutation-controller run` is the headless front-end (ADR 0002). Run it from the project root.
It stores the run in the workspace history, like an IDE run:

```bash
mutation-controller run --workspace <name> --target lib/comparison --break 70
```

- `--workspace` and `--target` are required. `--target` is a path under the workspace root: a
  folder, or a comma-separated list of files.
- Two gates. A full run gates on a score: `--break <0-100>`. A diff run (`--since`) gates on a count:
  `--max-survivors <n>`. `--break` with `--since`, and `--max-survivors` without `--since`, exit 64.
- `--break <0-100>` sets the full-run gate. A score below it exits 2. Without the flag, the workspace's
  `results.thresholds.break` is used. With neither, there is no gate and a scored run exits 0.
- `--covered-score` gates on the covered score instead of the mutation score. `--covered-score=false`
  overrides a `results.thresholds.coveredScore` set in config.
- `--report-out <file>` copies the run's JSON report.
- `--since <base-ref>` makes it a Diff run: only lines changed against the merge-base of
  `<base-ref>` and HEAD are mutated, plus staged, unstaged and untracked changes. See below.
- `--max-survivors <n>` (with `--since`) is the diff gate: more than `n` undetected mutants on the changed
  lines exits 2. `n` is a whole number, 0 or more.
- `--reuse` carries over results for files whose inputs are unchanged since the last full run of the same
  target, instead of testing them again (ADR 0003). Off by default in the CLI; the IDE reuses by default. See below.
- `--ratchet <run-id|latest-full>` also fails a run that regresses against a stored baseline run: any mutant
  that the baseline detected and this run does not, or (with `--max-drop <points>`) a score drop over the limit,
  both over the mutants the two runs share. `latest-full` is the newest full run of the target. A baseline with
  a different fingerprint only warns. The run prints "compared N of M mutants"; before a regression fails
  with exit 5, each newly survived mutant is re-run once and only those that survive again count.
- `--min-overlap <0-1>` (with `--ratchet`, default 0.5) is the least fraction of this run's mutants that must
  also be in the baseline. Below it, or with none shared, the baseline is not comparable and the run exits 6.
  A baseline for another target or from a narrowed run is not comparable either.
- `--max-new-survivors <n>` (with `--ratchet`, off by default) fails a run with more than `n` mutants that survive
  and are not in the baseline. `--max-drop` compares the whole-run scores.

Exit codes: `0` passed or no gate, `2` score below break, `3` no score (no valid mutants, or a diff run whose changed tests map to no source),
`4` partial or incomplete run (the adapter reported `partial`, no finished run, or timed out), `5` regression
against the ratchet baseline, `6` no baseline to compare against, or one that is not comparable (low overlap,
narrowed, another target), `64` usage error, `1` crash, `130` interrupted.
A sampled run gates too, and its summary says `(sampled)`.

### Offline HTML report

```bash
mutation-controller export-html <run-id> --workspace <name> [--out <file>]
```

Writes one self-contained HTML file for a stored run: the mutation-testing-elements bundle and the report are
inlined, so it opens offline. The default output is `<run-id>.html` in the current directory.

### Pull request runs (`--since`)

```bash
# CI: the checkout needs the base branch and enough history for a merge-base.
git fetch origin main --depth=200      # or fetch-depth: 0 in the checkout step
mutation-controller run --workspace app --target lib --since origin/main --max-survivors 0
```

- No changed line in the target: exit 0, "nothing changed", no adapter started. In a monorepo, a change that
  lies entirely outside the workspace is the same: exit 0, with "(N files changed outside this workspace)".
  Only a workspace directory that git cannot find in HEAD although it tracks files there exits 64.
- A base ref that does not exist, a shallow clone without a merge-base, or no git work tree: exit 64
  with a message naming the base. Fetch more history and rerun.
- A change that touches test files (an edit, a deletion-only hunk, a deleted file, or a shared helper under a
  tests directory) is not a free pass. Each changed test is mapped through `listTargets` to the source files it is
  related to (by `listTargets`, naming or learned links; a `tests.always` test relates to everything and so maps to
  nothing), and those sources are mutated in full. When nothing maps, the run has no score and exits 3: "only
  tests changed, no source file found" (the mapping worked and found no source in scope, or the changed file was
  a deleted test or a helper that is no test itself), or "only tests changed, cannot map tests to sources" (the
  discovery failed or printed output that was rejected, or a workspace without `listTargets` found no link). A pipeline
  should read exit 3 as "no score", not as a pass. A workspace without `listTargets` (PIT) maps through naming and
  learned links where the adapter reports any (PIT reports none today, so it maps by naming only), and the run says
  "mapping from history"; a deleted test still cannot be mapped, and a changed test that maps to nothing is named in a
  warning. A stale learned link alone is no evidence. Such a run can miss sources: it is not a gate for removing tests.
  A ratchet re-runs at most 25 newly survived mutants; the rest stay regressions with a warning. Stryker.NET declares `listTargets`
  (`stryker-net.json`, `Program.cs`) and maps it like Dart. A run whose mutants are all CompileError or Ignored also
  exits 0 and names that; a run whose only mutants are RuntimeErrors has no score and exits 3, as a full run does.
- Gate: a diff run is stored as a subset and is never the shown score. It has no percentage: with
  `--max-survivors N`, the run fails (exit 2) when Survived plus NoCoverage mutants on the changed lines exceed
  `N`, and every counted mutant is printed as `file:line · mutator[ · replacement]`. The `--covered-score`
  flag counts Survived only; a diff run takes it from the flag alone, so `results.thresholds.coveredScore` in config
  (which is for a full run's score) does not narrow it. Killed, Timeout, CompileError, RuntimeError and Ignored (including mutants an ignore matched)
  never count. Without `--max-survivors` the run only reports ("diff run not gated: N undetected on changed
  lines") and exits 0. A `results.thresholds.break` in config does not apply to a diff run. A diff run never samples.
- An adapter that declares the `changedLines` capability tests only the mutants on those lines; any other
  adapter tests every mutant in the changed files and says so. The controller also drops, by line number, any
  mutant in the final report that lies outside the changed lines, and warns with how many it dropped.
- Scope: a diff run mutates added and modified lines only. A hunk that only deletes lines mutates nothing, and
  an edit can weaken coverage of code elsewhere that the diff does not touch, so a diff run never replaces a
  full run. It is stored as a subset: it does not clear a stale badge, is not the shown score and is never a
  reuse source. History pruning keeps the newest full run of each target however many diff runs follow it.
- Git is run with every option that user config could change set explicitly (no path prefix, repository-root
  paths, no textconv, no external diff, submodules as a one-line change), so the parse does not depend on
  `diff.relative`, `diff.noprefix`, `diff.mnemonicPrefix` or similar settings.
- PIT limit: PIT reports the line of the compiled bytecode, so a mutant in code that Kotlin inlined from another
  file is matched against the line numbers of the file that holds the call, not the file that holds the code. A
  mutant PIT reports under a path that is not in the workspace (package and directory differ) is dropped, and so is
  one whose line cannot be mapped back to a source line (see the PIT adapter README).
- Unverified: a mutant inside a Kotlin `inline` function's own body may be NoCoverage and fail a zero-tolerance gate.

### Reusing results (`--reuse`)

Every full CLI run stores each file's import closure; only `--reuse` acts on it. A run with `--reuse` prints
"Reused N of M files" and tests the rest. Reuse needs the adapter to declare `fileTarget`, `describe` and
`listImports`; without any of them every file is tested again. When reuse is wanted but cannot work the run says so once: "Reuse is off: the adapter has no List imports command, so every file is tested again" without `listImports`, "Reuse is off: List imports ran but printed no import graph, ..." when it prints no usable graph, and "Reuse is off: List imports failed, ..." when it fails. A run that did not ask for reuse is told nothing. Only source files (`sources.include`) are planned, plus any other file with earlier mutants; a source file with no mutants is tested every run and named in the summary (the first five, then "and N more"). Diff, sampled, narrowed and audit runs never reuse.

Tests are judged by one rule: every test the run uses is a seed of every target file's closure (see ADR 0003). On a restricted run of an adapter that declares `testSelection` those are the selected tests; otherwise every discovered test (`tests.include` minus excludes). Killed, Survived, NoCoverage, CompileError and Ignored results are reused when the closure is unchanged; Timeout, RuntimeError and Pending are never reused. The limits: on a run of several files an edit to any test the run uses, or to anything such a test imports, tests every file again; on an unrestricted run, or any run of an adapter without `testSelection`, any test edit does, and so does an edit to a source those tests import, including another target file. Staleness and reuse can disagree in both directions. Reuse is also off, with a note, when the run's tests are unknown ("Reuse is off: the tests the run uses are unknown, ..."), a test the run uses is not in the import graph ("... is not in the import graph, ..."), a file the run uses or its tests import cannot be read ("... cannot be read, ..."), or the adapter has no per-file target ("... the adapter has no per-file target, ...").

- Generate code (build_runner and the like) before the run. Generated files are inputs like any other, and a
  closure that names a file missing from the tree is never equal to a stored one, so the file is tested again.
- Restore the history directory only from a full, non-diff run on the base branch. A diff run is a subset and is
  never a reuse source; history restored from a feature branch would reuse results for code the base lacks.
- Run a nightly job without `--reuse` on the base branch and keep its history as the next baseline. It refreshes
  every file, so no result is carried more than five runs without being verified again.
- Closure hashes are of file content as read. If checkouts differ in line endings between OSes, keep history per
  OS or normalise line endings in the checkout.

**Granularity and measured gain per adapter.** The import graph is as fine as the adapter can make it without a compiler front end:

| Adapter | Graph | Edge |
|---|---|---|
| dart_mutant | file | each `import` |
| pit-maven, pit-gradle | package (Java and Kotlin) | own package, and each imported package |
| stryker-net | project | own project and its `ProjectReference` closure |

Measured gain (`validation/measurement/RESULTS.md`, script `validation/measurement/measure.py`; a synthetic workspace of 51 files with 501 mutants on pit-maven and 650 on stryker-net; median of 3; pit-gradle and dart_mutant not measured):

| Adapter | Unchanged rerun | After a leaf, hub or test edit |
|---|---|---|
| pit-maven | 93% faster, 51 of 51 files reused | 0 of 51 reused, no gain |
| stryker-net | 34% faster, 50 of 51 files reused | 0 of 51 reused, no gain (timings differ by up to 30% either way, which is noise) |

Read these numbers for what they show:
- **The 0% after an edit is the seeding rule, not the graph.** Every test the run uses seeds every closure (ADR 0003), and the measured run is unrestricted, so an edit to any test, or to any source a test imports, tests every file again. That holds on dart_mutant too. The measurement therefore does not say whether package or project edges cost anything; only a run restricted to a few files with selected tests would. Package or project edges can only add to what the seeding rule already invalidates.
- **The unchanged-rerun gain is the tool not starting.** When every file is reused the adapter is not started, so the time is the controller's own. One file with no mutants is tested on every run, and that starts the adapter, with its build and initial test run: on stryker-net `Core.cs` (`Base() => 3`) has none, which is why 50 of 51 saved 34% and not more. Real Java and C# code has interfaces, records and data classes with no mutants, so expect the stryker-net figure on both adapters.
- The numbers belong to one synthetic workspace on one machine: cheap tests, so fixed tool overhead dominates.

On PIT and Stryker.NET, expect reuse for an unchanged rerun (a retry after a failed CI step), not after an edit. `listImports` still ships for them so import-driven Outdated works.

`staleness.transitiveDepth` counts hops of the graph the adapter prints. On PIT and Stryker.NET each package or project is printed as a ring (one chain through its files, plus the edges to the rings it imports), so a depth below the package or project size can miss dependants of an edited file, which then lack the Outdated badge. Reuse is not affected: it follows closures to the end, whatever the depth.
