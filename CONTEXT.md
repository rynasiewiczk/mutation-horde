# Mutation testing controller

The controller that runs mutation tools through adapters and records their results. Two front-ends
share it (ADR 0002): the IDE plugin (`ui/`), which shows the results in the Mutation Explorer, and
the headless CLI (`cli/`), which gates a build. The controller itself lives in `core/`, which has no
IntelliJ dependency.

## Language

### Product names

**Mutation Horde**:
The IDE plugin's public name (Marketplace listing, `<name>`). The plugin id `pl.rynasiewicz.mutationtestrunner` and the notification group id `Mutation Test Runner` are unchanged.

**Mutation Settings**:
The Settings | Tools page of the plugin. Never the tool window.

**Mutation Explorer**:
The tool window. Never the Settings page.

**Related tests**:
The Mutation Explorer section listing the selected target's tests, each tickable; the ticked ones are what a run uses. A global preference (Mutation Settings | Explorer, "Show related tests", off by default) shows it, effective after the project is reopened; hidden, all related tests stay selected, so a run uses all of them.

### Setup

**Workspace**:
One root folder in the project mutated by one adapter, with its own sources, tests and settings.
_Avoid_: Module, project, target

**Adapter**:
The program that drives one mutation tool through the controller's protocol.
_Avoid_: Plugin, runner, driver

**Adapter descriptor**:
The data that tells the Configuration wizard how to detect, check, install and configure one
adapter.
_Avoid_: Adapter manifest, preset (a preset is test naming only)

**Configuration wizard**:
The guided flow that writes a project's controller configuration files. It holds no state of its
own: the files are the only source of truth.
_Avoid_: Setup assistant, onboarding

**Install hint**:
The optional `install` block of one prerequisite in an Adapter descriptor: a docs link, the exact
command (argv) that satisfies it, and who runs that command (`runBy`: `user` or `wizard`). Only a
project-local, idempotent command may be `runBy: wizard`; installing tools or SDKs stays with the
user.
_Avoid_: Installer, install script, fix

**Setup problem**:
An adapter's `BROKEN_INSTALL:` report that its tool is installed but cannot work (for StrykerJS, core's
dependencies do not resolve). It shows as a red Explorer banner per workspace, blocks every run action, and is cleared by
a passing Re-check or a finished run. "Fix command" is its term for the copyable command; the Install hint is the
wizard's separate concept. Not the wizard banner of `ExplorerModel.SETUP_PROBLEM_TEXT` ("Targets could not be listed").
_Avoid_: broken install (in UI text), setup error, test failure

**Prerequisite guide**:
The Configuration wizard step that lists every prerequisite of every checked workspace with its
status and offers Open docs, Copy command, Run (only for `runBy: wizard`, in a trusted project,
after confirmation) and Re-check. It warns but never blocks Next or Finish.
Its status words, shared with the setup summary through `PrerequisiteGuide.statusLabel`: "Installed
<version>", "Not found", "Too old (need ≥ <min>)", "Created during setup". No rows reads "No
prerequisites to check"; every row found reads "All prerequisites found". The same words appear in the
technical details and in the Preview step, which reads the guide's rows and starts no process. A row still
being checked reads "<name>: Checking…", and Preview then notes "Prerequisites still being checked are
checked again after Finish."
_Avoid_: Installer step, dependency check, setup step

### Explorer and runs

**First-run state**:
What the Explorer shows before there is a tree to list: one of untrusted, untrusted with no config, no config, config errors, newer config, executable not found, listing failed, no targets, or ready with no runs. Each state has one sentence and its links (Trust Project..., Set Up Mutation Testing..., Open Config, Show Output, Check Setup, Run Mutation Testing, ...), and each link names what it does. `FirstRunView` decides it from trust, the config load result and version refusal, the last target listing and whether a run exists; the Explorer panel only renders it and performs a link. It is not the tree's own "nothing matches" text for a search.
_Avoid_: Explorer onboarding (onboarding is an _Avoid_ word under Configuration wizard), empty state

**Explorer session**:
Everything one Explorer load found, as one immutable value (`ExplorerSession`), plus the pure questions the Explorer panel asks of it: the tree roots, the first-run view, whether each action is shown and enabled and why not, the plan an action would launch (Run, Run Outdated, Audit Ignores, Run Survivors, Re-run this mutant, Ignore...), and what the Survivors pane, audit pane and banner say. The panel builds a new session off the EDT on every load and publishes it once; it passes the selection (tree selection, survivor row, ticked tests) into each query, and the session holds none of it. The session does no I/O: file checks and the pooled report reads take injected functions, and it carries no IntelliJ type. The panel only renders its answers, forwards events and performs the side effects (launch, open editor, write a document, show a dialog). Layering follows ADR 0002.
_Avoid_: Explorer state, panel state

**Execution policy**:
The rules for what the plugin may start from a project's config and the one sentence to show when it may not: whether the project may launch adapter commands, whether an argv may run now, and why not (reasons RUN, DISCOVERY, SETUP_COMMAND, READ_TESTS). Before the project is trusted nothing the config supplies runs, only a bundled prerequisite probe whose first argument is not repo-relative; `${env:...}` never chooses the program; the local layer sets no commands. `ExecutionPolicy` holds the rules and the sentences; trust itself comes from the IDE through `isTrustedForMutationRuns`. Config loading (`ConfigLayers`, `ArgvRules`) validates the same rules at load time and does not decide trust.
_Avoid_: Trust check, guard

**Check Setup**:
The action that runs the bundled descriptor's prerequisite probes for one adapter and shows one row per prerequisite with a fix-it line per failure. Before the project is trusted it runs only probes whose first argument is a program on `PATH`, never one the checked-out repo supplies.

**needs a newer plugin version**:
How the Explorer words a config or adapter protocol newer than this plugin reads. It is not counted as a config error; the links are Check for Updates and Open Config.

**sampled (n/file)**:
How a run is labelled when its `run` command passes a raw `--sample N` (dart_mutant: N mutants per file) without the adapter declaring the `sample` capability. Its score is an estimate, never the shown score or a staleness baseline, and the run is never the older run of a Newly survived delta.

**Jump to Source**:
The Mutation Explorer action that opens the editor at a target or a surviving mutant.
_Avoid_: Open Source, Go to source, Navigate

**Outdated**:
A Mutation Explorer target whose last full run no longer matches its inputs: source, tests, settings
or imports changed since. Its score is shown with a `~` prefix. Code identifiers keep `Stale*`.
_Avoid_: Stale (in UI text)

**Needs attention**:
The Mutation Explorer filter that keeps only targets that are not run, outdated or without related
tests. Dismissed targets count as up to date.
_Avoid_: Stale only

**Not reached by the selected tests**:
A survivor the run's selected tests never executed (a NoCoverage mutant). It is a runtime fact, not
the discovery fact "No related tests found", and the two never share an icon.
_Avoid_: Uncovered, No coverage (in UI text)

**Dismiss 'Outdated: tests changed'**:
The Mutation Explorer action that hides a target's "tests changed" badge for the tests' current
content, so the target reads as fresh. A further change to those tests brings the badge back. On a
folder it dismisses every file below it. "Restore Dismissed Badges" in the gear menu undoes every dismissal.
_Avoid_: Ignore, Acknowledge, Mark fresh, Snooze

**Ignore rule**:
An entry of `mutation-ignore.json` that marks mutants as not worth killing, by `path` glob or
`call` pattern, optionally only for some mutators, always with a reason. A covered mutant reports as
Ignored, outside the score. Which mutator names a filter takes (a diff text on Dart, a mutator id on PIT, a
Stryker type), what `call` reaches (a Dart statement, a PIT call and its operands, a Stryker.NET method) and
whether the mutant is tested first are per adapter: "not tested" holds only for filters applied before testing.
Only an adapter declaring `ignores` reads rules.
A path rule without mutators on StrykerJS excludes the file instead: it is never mutated, has no mutants, is absent
from the report and the denominator, and is not Ignored (an Ignored mutant was generated and, on StrykerJS, tested).
_Avoid_: suppression, skip list; Exclusion as a synonym of Ignored (it names only the StrykerJS file case above)

**Inline marker**:
A comment that ignores the mutants whose edit starts on the next code line, written by Ignore... in the
shape the adapter's *marker dialect* describes: `// mutation-ignore next-line [<filter>] : <reason>`, Stryker.NET's
`// Stryker disable once <Type> : <reason>`, StrykerJS's `// Stryker disable next-line <mutatorName>: <reason>`.

**Marker dialect**:
The description of an adapter's inline marker: comment prefix, reason separator, where the filter comes from
(the mutant's diff, the mutator id, or the adapter), which characters a filter may not hold, and whether a
missing filter blocks the marker. Descriptor and config key `ignoreMarker` (`configVersion` 2, ADR 0006); the
short-hand `ignoreMarkerDialect` (`mutation-ignore`, `pit`, `stryker`, `stryker-js`) names a built-in one.
_Avoid_: Comment style, syntax flag

**Filter source**:
Where a marker dialect takes its filter from: the mutant's `diff`, the `mutatorId`, or the `adapter` (its
*marker filter*).
_Avoid_: Filter origin

**Marker filter**:
The token an adapter reports for one mutant (`ignoreMarkerFilter` on the report's mutant) for the marker to
name, e.g. Stryker.NET's mutator type. Not the *mutator id*, which is what the report calls the mutator.
_Avoid_: Mutator type (a Stryker.NET value of it), ignore token
_Avoid_: Pragma, annotation, ignore comment

**Stale ignore**:
An ignore rule or inline marker that matched no mutant in the files a run covered. The run warns
about it and does not fail.
_Avoid_: Unused ignore, dead rule, Outdated (that word is for targets)

**Audit verdict**:
What an Audit run says about one ignore, from the adapter's `auditVerdict` on each mutant it covers; the strongest
wins: Still needed (`stillNeeded`, a survivor) > Inconclusive (`inconclusive`: error, timeout, or a survivor of
narrowed tests) > Not reached by the selected tests (`uncovered`) > No longer needed (`noLongerNeeded`, every
mutant killed). Only No longer needed means the ignore can be removed.
_Avoid_: Uncovered (in UI text), unknown

**Audit run**:
A run with every ignored mutant tested, to find the ignores that are no longer needed (the mutant
is now killed). A Timeout is detected for the score but only Inconclusive for the audit (ADR 0001). It never
becomes the shown score, a staleness baseline or a run-to-run change. A run whose tests the user narrowed by hand
cannot prove an ignore still needed (narrowed tests). An ignore the adapter cannot test, such as a Stryker.NET comment ignore, is counted as
not audited (`runFinished.unaudited`) and never reported as still needed.
_Avoid_: Verify run, check ignores, dry run

**Mutant key**:
The identity of one mutant across runs, so two runs can be compared. Written `v1:file|mutator|replacement|hash|ordinal`: `hash` is the first 16 hex characters of SHA-256 over the original line (CRLF read as LF, trimmed, internal spacing kept), and `ordinal` counts earlier mutants in the same file with the same `file|mutator|replacement|hash`, in report order, so identical lines stay apart. An adapter with stable ids keys by `id:<id>` instead. When the line text is unavailable the key falls back to the position and is unstable. The `v1` prefix is the key version: a format change bumps it and stored entries migrate on load.
_Avoid_: Mutant id, fingerprint, position (a position is only the unstable fallback)

**Newly survived**:
A mutant with the same Mutant key that was Killed or Timeout in the older run and is Survived or Not reached by the selected tests in the newer run. The Explorer and the run summary show the count as "N newly survived". No delta is shown when either run is an Audit run, a PIT-partial run (never stored) or a run with the tests narrowed by the user. A subset or Diff run, or a sampled run as the newer run, counts only the keys it shares with the older run; a sampled run is never the older run. The older run is the nearest older run of the same target that qualifies: sampled runs are skipped (the one deliberate exception), and the search stops, with no delta, at a run from before an adapter or tool version change (reset only on a major version change of a `stableIds` adapter, any version change of an adapter without `stableIds`, or a tool version change) and at a History row that was discarded or unreadable (shown as a fresh baseline); it never falls back to an older run. Counted pairs: Killed or Timeout to Survived or Not reached (NoCoverage), and the mirror for newly killed; CompileError, RuntimeError and Ignored on either side never count. Reuse is refused on any adapter or tool version change, including the minor ones that do not reset the delta.
_Avoid_: Regression (the Ratchet's exit 5), new mutant (a new mutant is a key absent from the older run). A New survivor is a different thing.

**Newly killed**:
The reverse of Newly survived: a mutant with the same Mutant key that was Survived or Not reached by the selected tests in the older run and is Killed or Timeout in the newer run. Same run-pair rules as Newly survived.
_Avoid_: Fixed, resolved

**Per-mutant timeout (seconds)**:
How long one mutant's test run may take before it counts as timed out. The same words label the
field in the Configuration wizard and in the run configuration. A ceiling on most adapters; on StrykerJS the value is
added to the dry-run time, so it is a minimum, not a ceiling.
_Avoid_: Mutant timeout, timeout (s)

**Parallel jobs**:
How many mutants run at once on this machine.
_Avoid_: Jobs, workers, concurrency

**Nested**:
Whether a run's target includes its subfolders (config `nested`; the adapter's recursive versus
`--no-recursive`). Empty or Default uses the config files' value.
_Avoid_: Higher-order mutation, mutants inside mutants, recursive

**Re-run this mutant**:
The Mutation Explorer action on one Survived or Timeout mutant. It runs only that mutant, against the
tests selected for it, and reports the mutant's new status. An adapter that takes a file target but no mutant
target (StrykerJS) reruns the survivor's whole file instead. How the adapter does it is its own (dart_mutant
applies the mutant to the target file in place; the descriptor key `mutantRunMutatesInPlace` says whether the
editor is locked). The controller names the mutant to the adapter in the `MUTATION_RERUN` file. The result is a
subset result: until the next full run, the score still counts the mutant as it was. Refused while
the target file has an unsaved editor buffer. Not offered for NoCoverage mutants (never applied) or
CompileError mutants (cannot be tested).
_Avoid_: Rerun Failed (that action reruns whole test files), Rerun, retest, quick run

**Per-test view**:
The Mutation Explorer popup of one run's results grouped by test: the tests of the last scored run ordered
by the mutants each killed, then the tests that killed none, each row opening its test file. When the adapter reports
coverage, a row also shows the mutants the test covered but never killed. It needs the adapter to report which
test killed each mutant; an adapter that does not report it has no kill data to show.
_Avoid_: Test matrix (the code's name for the data), kill map, per-test tab

### CI gate

**Break threshold**:
The score below which a headless `mutation-controller run` exits 2: the `--break <0-100>` flag, or
the workspace's `results.thresholds.break` config key. A score at or above it passes. With no break
set there is no gate. Gates on the covered score when Gate on covered score is on (`--covered-score`).
_Avoid_: Threshold, gate score, min score

**Diff run**:
A run that mutates only the lines changed against the merge-base of a base ref and HEAD, plus staged,
unstaged and untracked changes (`--since <base>` in the CLI, "Run on Changes Since…" in the Explorer, run configuration named "Mutate <target> (since <base>)").
It is stored as a subset: never the shown score, never clears Outdated, never a Reused result source.
A Diff run with no changed lines ends with the root label "nothing to mutate" (with the shared "nothing changed" sentence, plus "(N files changed outside this workspace)" when git reports changes elsewhere), not a score.
Changed tests are mapped to the source files they are related to, and those run in full. When nothing maps, the run ends with no score for one of two reasons: "only tests changed, no source file found" or "only tests changed, cannot map tests to sources" (the CLI exits 3 on both).
Gated by the Diff gate.
_Avoid_: PR run, incremental run, changed-files run

**Diff gate**:
The CI gate of a Diff run: `--max-survivors <n>` fails the run (exit 2) when more than `n` mutants are
undetected on the changed lines (Survived plus NoCoverage; Survived only with the `--covered-score` flag; the config's `coveredScore` does not apply). It is a count,
never a percentage, and every counted mutant is listed. Without it a Diff run only reports. A full run is
gated by the Break threshold instead; `--break` with `--since` is a usage error.
_Avoid_: Diff score, diff break

**Reused result**:
A mutant result carried over from an earlier full run for a file whose inputs (content hash, import closure,
tests, fingerprint) did not change, instead of being tested again. The run's entry records how many files were
reused. Reuse from a tool's own incremental state (planned; no adapter uses tool reuse today) would not count as freshly verified. Off in the CLI
unless `--reuse` is given; a Diff run applies none.
_Avoid_: Cached result, skipped file

**Closure seeds**:
The paths a file's import closure starts from: the file itself and every test the run uses (the selection on a restricted run of an adapter with `testSelection`, otherwise every discovered test). The same test seeds are used for every file of a run, and the sorted seed list is part of the closure digest, so a test joining or leaving the run changes it.
_Avoid_: Related tests (for the seeds), own tests (`FileInputs.ownTests` keeps that name on purpose: it scopes staleness only)

**Run basis**:
Everything a run is judged against, gathered once before it starts and identically by the IDE and the CLI: the run fingerprint, the tests the run uses, the Reuse request (inputs and closures of every target file) and the closure digests stored with the run. A Diff run, a sampled run, an Audit run and a narrowed run have a fingerprint and used tests but no Reuse request and no closures (such a run is never a reuse source). A full run that did not ask for reuse still stores closures, so a later run can reuse it. Not the adapter's `prepare` command (ADR 0001).
_Avoid_: Run preparation, reuse wiring

**Ring**: the linear encoding of one package (PIT) or project (Stryker.NET) in `listImports` output: a cycle through its files plus one edge per importing file to each imported ring. Every closure equals the all-to-all closure and the output stays linear; `staleness.transitiveDepth` counts its hops.

**List imports**: the adapter command that prints the import graph as JSON (`listImports`); reuse and import-driven Outdated need it.

**Hop**:
One carry-over of a Reused result from one run to the next without a fresh test. A file's hop count
rises by one each time its results are carried over; at 5 hops (`MAX_REUSE_HOPS`) the file is tested again.
_Avoid_: Generation, step, reuse count

**Verified**:
The moment a file's results were last tested for real, by the run recorded as the Reused result's origin
(`ReusedFile.from`, dated by `verifiedAtMillis`, the time that run's verification started). A Reused result shows this date, not the date it was carried over.
_Avoid_: Checked, tested on (for a Reused result), reused on

**Mutator selection**:
The choice of which mutation operators an adapter applies in a run. The requested value is the workspace's
`mutators` config (include/exclude globs). `describe` reports the adapter's mutators before any selection (for PIT,
the build's own `mutators` list), so it is not the set a run applies. The names differ per adapter: PIT ids and
groups, Stryker.NET mutation types, dart_mutant `orig->repl` diffs. A glob that matches no mutant in the run is
warned about, not an error. An adapter that cannot honour the selection says so in a warning and uses every
mutator. For PIT an include replaces the build's `mutators` (it can name ids the build does not list, such as
`NON_VOID_METHOD_CALLS`) and an exclude is appended as `-ID`; the build must select the controller mutation engine
(`mutationEngine = "controller"`) or the selection is ignored. Each adapter descriptor declares how it honours the
selection (`mutatorSelection`): `generation`, where the tool is told which mutators to use so an excluded mutant is
never generated (PIT), or `pre-test-filter`, where the tool generates every mutant and the adapter drops an excluded
one before its tests run, never reporting it (dart_mutant: a closed binary whose `--operators` takes undocumented
categories that cannot name a single `orig->repl` diff; Stryker.NET: it applies `ignore-mutations` after creating
the mutants and lists them as Ignored, which the adapter drops from the report). `pre-test-filter` still pays for
generation.
_Avoid_: Operator filter, mutator profile

**Flaky test**:
A test whose outcome differs between two Unmutated test runs of the same shard, or that ran in only one of them. It is only flagged: the
run's `flakyTests` event names it (adapters that predate the event send `flaky test: <name>` warnings, still read) and the Explorer shows "N flaky tests" with the names in an expandable list; the history entry keeps the sorted names. A flaky test never
changes a mutant's status and nothing is re-run; on PIT it can still end the run Partial when it fails PIT's own coverage run, because PIT cannot continue.
_Avoid_: Unstable test, intermittent test. "Flaky kill" (re-running a Killed mutant whose only failing test
is flaky and reporting it as a RuntimeError) is not used: the flag-only decision of 2026-11-19 rejected it.
The status-preserving case is a Flaky-only kill.

**Unmutated test run**:
One execution of a shard's tests before any mutant is applied, so a failure or a differing outcome cannot come from
a mutant. The workspace `baselineRuns` setting (minimum 1; the adapter's default: dart_mutant 2, PIT and Stryker.NET 1, otherwise its own) sets how many a shard performs; only
an adapter declaring the `baselineRuns` capability honours it, and the setting is hidden for any other. Comparing the runs is how a Flaky test is found. Not the Baseline run, which is the
stored earlier run a Ratchet compares against.
_Avoid_: Baseline run (that term is the Ratchet's), warm-up run. The adapter's own log lines still say "baseline" for it (for example "baseline is red"): a leftover, not a second term.

**Unmutated-run cases**:
The shared golden cases (`adapters/contract/unmutated-run-cases.json`) every adapter declaring `baselineRuns` must pass: Unmutated test runs in (exit code and per-test outcomes, `notRun` the same as absent, null outcomes when no report was written), verdict out (green, Flaky tests, failing tests, warnings, all-crashed). It holds the comparison only; each adapter keeps its own report parsing.
_Avoid_: Baseline contract, flaky spec (Baseline run is the Ratchet's term)

**Ratchet**:
A CI check, `--ratchet <baseline>` on `run`, that fails a run when a mutant newly survives against a Baseline
run, or when the score drops by more than `--max-drop` points. Both are taken over the mutants the two runs
share, joined by the Mutant key. A newly survived mutant fails whatever `--max-drop` allows, so the point limit
bites only when a mutant leaves the score without surviving (for example, killed to compile error). Exit 5 is a
regression and exit 6 is no baseline (ADR 0002). A narrowed current run, a narrowed or Partial run baseline, and `--max-drop` over a sampled or subset run on either side are not comparable (exit 6), and `--max-drop` with `--since` is a usage error (exit 64).
_Avoid_: Regression gate, delta check

**Live events**:
The `mutantTested` events an adapter sends while a run goes, so the tree fills in as mutants are tested (capability `liveEvents`). An adapter without it may still send them all at the end. On Stryker.NET they come from a loopback endpoint the adapter hosts for the real-time reporter and are opt-in, because they force a loopback-only network proxy on the test run: a suite that calls other hosts fails. Each mutant is sent once; the final report stays authoritative.
_Avoid_: streaming, progress events

**Partial run**:
A run that did not finish all its work: the adapter reported `runFinished` with `partial: true` (a file that failed, a red Unmutated test run, a retired shard), exited non-zero after `runFinished`, timed out, or ended without `runFinished`. The controller never stores it as a full run and the CLI exits 4. The adapter's `partialReason` shows in the console's end line ("Partial run: no score. The adapter said: ...") and in the CLI's exit-4 message, and a run cancelled, timed out or crashed has its own wording there. Not a Diff run or a sampled run, which finish and are stored as subsets.
_Avoid_: Incomplete run, aborted run

**Ratchet overlap**:
The fraction N / M a Ratchet compares at: N is the number of current mutants with a stable Mutant key that the Baseline run also holds, M is the current run's mutants, Ignored ones excluded on both sides. The run prints "compared N of M mutants". Below `--min-overlap` (default 0.5), or with no shared key, the baseline is not comparable and the CLI exits 6.
_Avoid_: Coverage of the baseline, match rate

**New survivor**:
A mutant with a stable Mutant key that is Survived in the current run and absent from the Baseline run. Not a Newly survived mutant, which is in both runs. The ratchet prints "N new mutants survived (not in baseline)" and fails only past the opt-in `--max-new-survivors`.
_Avoid_: Added survivor

**Confirm re-run**:
The single re-run of each Newly survived mutant, with the adapter's `mutantTarget`, before the ratchet exits 5. Only a mutant that survives again counts as a regression, and one killed by a stable test, or that times out itself, is warned about as not reproduced. A re-run that cannot answer (it fails, times out, produces no result, ends NoCoverage, RuntimeError, CompileError or Ignored, or is killed only by Flaky tests) leaves the mutant a regression, with a warning. It guards against non-determinism such as a Timeout that turns into Survived. A survivor whose report names no covering test (dart_mutant records none) is re-run against the tests the run used for its file.
_Avoid_: Retry, second opinion

**Flaky-only kill**:
A Killed mutant whose only failing tests are Flaky tests. Its status stays Killed and its statusReason reads "killed only by flaky test(s): ...", so the score is unchanged and a reader can discount it. Nothing is re-run for it. Not the rejected "flaky kill" re-run, which would have reported it as a RuntimeError.
_Avoid_: Flaky kill, unreliable kill

**Baseline run**:
The earlier stored run that a Ratchet compares against: a run id, or `latest-full`, the newest full run of the
same target. It is resolved before the run starts, so `latest-full` never names the run being made. A baseline
with a different fingerprint only warns. Not Stryker.NET's `--with-baseline` baseline, which is a tool's own
incremental state (see Reused result); nor the `baseline-run` of the Stryker.NET spike. Not an Unmutated test run.
_Avoid_: Reference run, last run

**Committed config**:
`.mutation-controller.json`, shared through git. It holds only values that differ from the built-in defaults and no machine path (an absolute path anywhere in it, in an array too, fails the load). Whatever the loader rejects there, the Configuration wizard moves to the Local overrides by the same rule (`ConfigLayers`).
_Avoid_: Project config, shared config

**Local overrides**:
`.mutation-controller.local.json`, gitignored and per machine. It holds `jobs`, every machine path and the settings page's `timeout`/`sample` overrides, and names only workspaces the Committed config declares. A wizard re-run keeps every override it does not set itself.
_Avoid_: User config, local config

**Bundled listener**:
The prebuilt PIT listener jar the plugin ships inside the pit adapter bundle (`lib/`, and `m2/` as a one-version Maven repository). Gradle gets it through the adapter's init script, Maven through the Repository tail. Nothing is installed into the user's `~/.m2`.
_Avoid_: Published listener, listener install

**Repository tail**:
Maven's `maven.repo.local.tail` (3.9.0 or newer): a read-only extra local repository, here the adapter's `m2/`, consulted after the user's own.
_Avoid_: file:// plugin repository

**Supported range**:
The tool versions a descriptor says the adapter is tested with (`supported`, `from` inclusive, `before` exclusive). Outside it the prerequisite guide warns and the status stays OK. With `refuseOutsideMajor` a different major is Unsupported in the guide; refusing the run is not implemented yet.
_Avoid_: Compatible versions, version gate (that is the Adapter version gate, a different check)

### Release

**Contract major**:
One published version of the protocol or config schema, `schema/<name>/v<N>.json` on the project's GitHub Pages, its URL being the schema's `$id`. It is numbered on its own, apart from `protocolVersion` and `configVersion`: v1 covers protocol versions 1 and 2 and config versions 1 and 2. A published major never changes; any edit to the bundled schema, a description included, is published as the next major beside the old ones.
_Avoid_: Schema version (ambiguous with `protocolVersion`, `configVersion` and the report's `schemaVersion`)

**Adapter contract** (changelog):
The section of every `CHANGELOG.md` release section with four lines, Protocol, Config, Report schema and Mutant ids, each "no change" or the change plus "Migration: ...". A release section without it, or without Known issues, fails the release build.

**Beta channel**:
The Marketplace's custom `beta` channel, where a `vX.Y.Z-beta.N` tag publishes. A user joins by adding the plugin's beta repository and leaves by removing it once the stable fix ships; a stable tag publishes to the default channel only.
_Avoid_: EAP, preview
