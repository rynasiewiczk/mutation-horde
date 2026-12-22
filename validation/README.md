# Validation fixtures

Real-tool validation of the mutation controller on a small "Shop" project (Dart, Java, C#).
The spec and plan (`docs/conductor_tracks/mutation-controller/mobile_mutationvalidation_20261122/`) stayed in the
monorepo this project was extracted from. Commands below run from the repository root.

- `catalogue.json`: the single, language-neutral list of scenarios. A new scenario is added here first.
- `scenarios.schema.json`: shape of each fixture's `scenarios.json` manifest.
- `check.py` (stdlib only; tests in `test_check.py`): `compare`, `record`, `parity`.
  Run the tests with `python -m unittest validation/test_check.py`.

## Unit name mapping (`check.py parity`)

A catalogue unit is a PascalCase name, optionally under directories (`nested/deep/Tax`).

| Adapter | File |
|---|---|
| `dart_mutant` | `lib/<dirs>/snake_case.dart` |
| `pit-maven`, `pit-gradle` | `src/main/java/shop/<dirs>/PascalCase.java` |
| `stryker-net` | `src/Shop/<Dirs>/PascalCase.cs` (directories capitalised) |

`parity` reads capabilities, commands and source globs from `core/src/main/resources/adapters/<adapter>.json`.
Source files are the fixture's git-tracked files, so stage new files before running it.

## Driver: `validate.sh`

    bash validation/validate.sh [--adapter <id>] [--scenario <id>] [--keep]

Needs the launcher (`./gradlew :cli:installDist`, or `$MUTATION_CONTROLLER`).
The Gradle wrapper for it is `./gradlew validationTest [-PvalidationArgs="--adapter dart_mutant"]`: outside
`check`, `test` and `adapterContractTest`, it fails the build on exit 1 or 2. Arguments split on single spaces, and on Windows
`VALIDATE_BASH` must name Git Bash (plain `bash` there is WSL).
Prints `PASS|FAIL|SKIP <id> <reason>`; exit 0 all passed, 1 a scenario failed or parity failed, 2 setup or driver error.
`check.py parity` runs first and a failure stops the run. Tests: `python -m unittest validation/test_validate.py`
(a fake launcher stands in for `mutation-controller`; on Windows set `VALIDATE_BASH` if Git Bash is not found).

Per scenario the driver copies the fixture (tracked and untracked-not-ignored files) into a scratch dir, applies the
scenario's toggles, ignore variant and overlay, commits that as the base, then runs the descriptor's setup steps
and the manifest `steps`. Conventions a fixture follows:

- Toggle `<t>`: a file named `<path>.toggle-<t>` is renamed to `<path>` when the scenario lists the toggle.
- Ignore variant `<v>`: `ignore-variants/<v>.json` is copied over `mutation-ignore.json`.
- Overlay: deep-merged into `.mutation-controller.local.json` (created if absent); `workspaces` merge by `name`.
- Steps: `{"patch": "<file>"}` (`git apply`), `{"commit": true}`, `{"run": true, "flags": [...], "expect": "<name>"}`.
  A run step without `expect` is not judged unless it is the last one, which uses the scenario's `expect` (default: its id).
  Before a run with `--since` the scratch tree may show only the paths the patches touched; anything else is exit 2.
- Oracle: `expected/<adapter>/<expect>.json`. Beside the per-file histogram, an optional `intents` list
  (`{"file", "status", "reasonContains"}`) asserts that some mutant of `file` has that Stryker status and a
  `statusReason` containing the text, so a golden with the right `Ignored` count but the wrong source (a rule
  instead of a marker) fails. A malformed `intents` entry is exit 2.
- A catalogue entry with `requires` may not list in `notApplicable` an adapter whose descriptor meets those
  `requires`: `check.py parity` fails naming both.

### Adapter extraction

The plugin's extraction (`wizard/AdapterExtraction.kt`) works from resources bundled into the plugin jar and is not
callable headlessly. The driver therefore copies the adapter source tree (`adapters/<descriptor.adapter>/`), filtered by the
descriptor's `extract.include` and `extract.buildOutput`, into `.mutation/adapters/<adapter>/`. It writes no
`.adapter-version` stamp. Setup steps are the descriptor's wizard-run installs (`pub get`) and `adapter.prepare`.

Known gaps: the CLI prints no "newly killed" line, so the oracle has `newlySurvived` and `newSurvivors` only.

### Review-driven conventions

- The wizard gitignores `.mutation-controller.local.json`, so a fixture commits that file's content as `wizard-local.json`;
  the driver renames it to `.mutation-controller.local.json` in the scratch dir and merges the overlay onto it. An overlay
  may only name workspaces that `.mutation-controller.json` or `wizard-local.json` define.
- A run step without `expect` must exit 0 unless it carries `"expectExit": <n>`.
- A scenario with `"enabled": false` prints `SKIP <id> disabled`, and parity fails if its requirements hold.
- `requires` accepts `capability:<x>` (some descriptor must declare it) and `command:listTargets|listImports`.
- `--timeout <s>` (default 3600) wraps each run when `timeout` exists; `--build` builds the launcher if it is missing.
- A mutant that `GateDecision` turns from RuntimeError into Ignored ("tested despite matching ignore") counts as the class
  `IgnoreGuard`, so a broken harness cannot pass as an ignore-guard hit.
- Adapter extraction copies git-tracked adapter files, honours `extract.exclude` and drops root `test/`, like the plugin
  bundle. The copy has no `.adapter-version` stamp, so the run fingerprint has no `ADAPTER_FILES` key (`Fingerprint.kt`);
  Reused-result scenarios must not depend on it.
- Dart fixtures (Phase 2): commit `pubspec.lock`; gitignore `.flutter-plugins*` and `.dart_tool/`, since `pub get` writes them
  and a Diff run counts untracked files.
- Dart CompileError spike (Phase 2, 2026-11-22): `nested/deep/Tax` uses `~/`, but dart_mutant 0.5.1 produced a single mutant for it
  (no `~/`→`/` type change), and no other Shop construct yields a mutant that fails to compile. The Dart `compile-error`
  scenario is `notApplicable` with that reason in `catalogue.json`.
- Recording goldens: `validate.sh --record` (or `--record-killed-by`) writes `expected/<adapter>/<expect>.json` from the run instead
  of comparing; review each file by hand before commit. dart_mutant shards live under `C:/mshards/<first 16 chars of the scratch
  dir>`; the scratch dir name starts with a per-run tag so stale shards of deleted scratch repos never collide. Delete old
  `C:/mshards/*` dirs occasionally. On Windows, `dart_mutant.bat` must be on PATH (a pub-global install provides it).
- JVM fixture (Phase 3, Maven/PIT): only units whose scenarios apply to PIT exist (Pricing, Discount, Loops, Constants,
  `nested/deep/Tax`), because `parity` flags a source file no applicable scenario maps. Thresholds are bracketed around the
  2/3 score (`--break 66` passes, `67` fails). `Constants` is a compile-time constant that javac inlines, so on the JVM it is
  never loaded; it still yields zero mutants (exit 3). Pricing/Discount/Tax use `int`, only Loops uses `long` (spec FR 1 says
  `long`; the goldens were recorded with this shape).
  Findings: `per-test-view` targets `Discount.java` because a directory target `src/main/java/shop` gave
  "No related tests ... nothing to run" on PIT, and the PIT report's `testFiles` maps each killer to its test source file (golden: `src/test/java/shop/DiscountTest.java`); `unknown-mutator-glob` ends exit 4 with no report and no `warning:` line because PIT stops at the engine stage when
  it generates zero mutants, before the listener is built (Constants differs: its mutants exist but none are generated for it
  by a filter). The goldens pin today's behaviour; the fixes will turn them into FAILs.
  The listener jar carries `Implementation-Title`/`-Vendor`, which PIT 1.30.1 requires of an engine plugin.
  `wizard-fixtures/pit-maven/configured/expected.json` counts this fixture's sources (`targets`): adding a unit changes it.
  Parity Phase 2 (mobile_mutationparity_20261122): MathUtil, Audit and Checkout were added for the ignore, inline-marker, `call`-rule and
  stale-ignore scenarios (the ignore machinery is PIT-side now, so those catalogue entries are applicable to `pit-maven`); the audit run has no
  scenario (the CLI cannot start one). The fixture pom and `.mutation-controller.json` carry listener 1.1.4, `minAdapterVersion` and
  `ignoreMarkerDialect: pit`: a fixture still on listener 1.0.0 runs without the ignore machinery and silently passes nothing.
  Flaky parity (mobile_mutationflakyparity_20261122 Phase 3): `Flaky` (counter file `flaky.counter` in the project directory, ignored by git; `FlakyTest` alternates only when `MUTATION_UNMUTATED_RUN` is set, which the launcher sets for the Unmutated test runs, so the golden asserts real statuses) plus the `flaky` toggle `FlakyTest.java.toggle-flaky` and the `broken` toggle `DiscountTest.java.toggle-broken` back the `flaky-test`, `red-unmutated-run` (N = 2) and `red-suite-single-run` (N = 1, PIT's own red-suite check) scenarios. `flaky-test` asserts the `flaky test:` warning the controller derives from the `flakyTests` event. The fixture `.mutation-controller.json` carries the launcher `run`, the `jar` prepare step and `baselineRuns`; keep it in step with `pit-maven.json`.
  Full `validate.sh --adapter pit-maven` run: 17 PASS in about 7 minutes (2026-11-23).
- .NET fixture (Phase 4, Stryker.NET 5.0.0): units Pricing, Discount, MathUtil, Loops, `Nested/Deep/Tax`, Constants, Codes (only those a
  Stryker.NET-applicable scenario maps). `Codes` switches on literal case labels: Stryker.NET does not mutate const fields, and a mutated
  label is not a constant expression or duplicates another, so it is CompileError 2, RuntimeError 0. Only the TFM is pinned; the host SDK
  is whatever is installed (recorded on 10.0.102). Thresholds are bracketed around Pricing 50% (`--break 50` passes) and Discount 75%
  (`--break 76` fails). Pricing shows 3 Ignored from Stryker's block-already-covered filter. `unknown-mutator-glob` asserts stdout: the adapter's warnings reach stdout, not `warning:` lines.
- .NET fixture (parity Phase 4, mobile_mutationparity_20261122): Audit and Checkout were added for the `call`-rule scenario; `MathUtil` no longer carries its `// Stryker disable` comment in the tree, the `stryker-disable-comment` and `inline-marker` scenarios add it by patch (the comment on line 7 is the source named in the golden). `ignore-rule-equivalent` uses a rule with a mutator filter, so its mutants are tested and relabelled Ignored; the audit run has no scenario (the CLI cannot start one, as for PIT). Stryker.NET 5.0.0 treats any `baseline` section as switching baseline mode on, so the adapter writes one only when the user's config has it; a real run found this, the fake-runner tests could not. Adapter warnings appear on stdout (`stdoutContains`), not as `warning:` lines.

## Dogfooding gate helpers

- `oracle.py compare --standalone A.json --plugin B.json`: a standalone tool's Stryker report against the plugin's;
  checks mutant count, per-status counts and score. Exit 0 equal, 1 differs, 2 unreadable report.
- `gate_status.py <spec.md>`: reads the friction log; fails on a Blocker not fixed or a Major neither fixed nor
  deferred with a workaround, lists other open entries, prints the sign-off template when the gate holds.
  Session and scenario coverage stay a hand check.
- Tests: `python -m unittest validation/test_gate.py`.
- `oracle_dotnet.sh --repo <dir> --workspace <name> --target <file>`: runs standalone `dotnet stryker` and the plugin CLI on one file of a pinned, clean checkout, then calls `oracle.py`. Needs the CLI launcher and dotnet-stryker 5.0.0; not yet exercised on a real project.
- `oracle_strykerjs.sh --repo <dir> --workspace <name> --target <file>`: same check for StrykerJS (`npx stryker run` against the plugin CLI, on a checkout with `npm install` done). Not yet exercised.
- `cli_session.sh --repo <dir> --workspace <name> --adapter pit|dotnet|dart|strykerjs --target <file> --ignore-line <N> [--ignore-filter <F>] [--ignore-delta <n>] [--cancel-after <s>]`: the dogfooding session cases through the CLI on one pinned, clean checkout with the wizard already run. Cases: full run, unchanged `--reuse` rerun (every file reused unless the target holds a Timeout, which is re-tested by design), rerun after an edit, ignore marker, graceful cancel, `--since HEAD` diff run on a mutant-bearing line. Exit 0 all passed or skipped, 1 a case failed, 2 setup error (including an `--adapter` that does not match the workspace's `ignoreMarkerDialect`), 3 uncommitted changes. The logic (dialect and filter per adapter, what a workspace's `fileTarget` + `listImports` and `changedLines` imply, exact exit codes per case, the ignore and diff checks) lives in `oracle.py` and is covered by `test_gate.py`.
  - Not covered (IDE only): Rerun Failed, Audit Ignores, IDE restart. Not covered at all: a hard kill of the controller (no expected behaviour written down yet).
  - Cancel sends SIGINT to the controller's JVM only, so the CLI's shutdown hook cancels, kills the tool's tree and restores the files; it then asserts exit 130, no process seen during the run alive, a clean `git status -uall` before the script's own restore, no report or stored file, and no `.stryker-tmp` or `StrykerOutput`. Git Bash cannot deliver SIGINT to a native Windows process (probed 2026-12-13), so on Windows the case is skipped; it has not been run on Linux or macOS.
  - Ran on scratch copies of `validation/dart`, `validation/dotnet`, `validation/jvm` (`check.py prepare`, `git init`, the built listener jar copied into `.mutation/adapters/pit/lib/`) and the StrykerJS `ui/src/testUi/fixtures/js-ts` fixture (descriptor-built config with `defaults.jobs`), 2026-12-13: five cases passed and cancel skipped on each. Stryker.NET `once` covers a whole syntax construct and ignoring one mutant can change another's status, so the ignore case counts the mutants whose reason names the marker; use `--ignore-delta` for the exact number.
