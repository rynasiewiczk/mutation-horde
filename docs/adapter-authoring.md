# Writing a mutation controller adapter

This guide is the adapter contract: what the mutation controller runs, what it passes in, and what it reads
back. It is written for a person adding an adapter and for the `new-mutation-adapter` skill, which reads it
at run time instead of keeping its own copy. Terms follow
[`CONTEXT.md`](../CONTEXT.md) (Workspace, Adapter, Adapter descriptor, Install
hint, ...). The design is [ADR 0001](adr/0001-mutation-testing-controller.md); file-level reuse is
[ADR 0003](adr/0003-mutation-file-level-reuse.md).

**This guide is checked by a test.** `AdapterAuthoringGuideTest` (in `core`, run by
`./gradlew test`) fails when this file does not name, as a backticked token, a capability, an event type, a
property of the descriptor schema, a `MUTATION_*` variable the controller sets, an argv variable, or an
adapter command. Each set is read from the code or schema when the test runs. If your controller change broke
the build there, explain the new name here.

Paths below are relative to the repository root (this guide sits in its `docs/`). Kotlin
files are under `core/src/main/kotlin/pl/rynasiewicz/mutationtesting/` (core) or
`ui/src/main/kotlin/pl/rynasiewicz/mutationtesting/` (ui).

The reference adapters are worked examples of everything here:

| Adapter folder | Tool | Shape |
|---|---|---|
| `adapters/pit` | PIT | cooperative: a PIT listener emits live events |
| `adapters/stryker_net` | Stryker.NET | cooperative: reads the tool's report at the end |
| `adapters/strykerjs` | StrykerJS | cooperative: a StrykerJS reporter plugin emits live events (`planReady`, `mutantTested`; no `mutantStarted`) |
| `adapters/dart_mutant` | dart_mutant | hostile: a `dart` shim, diff-reconstructed events, shards |

## 1. Commands

A workspace's `adapter` block (`core/src/main/resources/schema/mutation-controller.schema.json`,
`$defs/workspace/properties/adapter`) holds argv templates. `CommandRunner` (core `controller/CommandRunner.kt`)
runs each one **without a shell**, with `${workspaceRoot}` as the working directory, after expanding
variables (section 4). Each argv element expands to exactly one argument. Every config key, the adapter block's
included, is listed in the generated [configuration reference](config-reference.md).

| Command | Required | What it does |
|---|---|---|
| `prepare` | no | Runs once before `run` (for example, building the adapter). A non-zero exit ends the run as "prepare failed". |
| `describe` | no, but needed for reuse | Prints one JSON document (protocol schema `$defs/describe`) on stdout: what a run depends on. See below. |
| `listTargets` | no | Prints `[{"target": ..., "tests": [...]}]` (protocol schema `$defs/targets`): targets and their related tests, workspace-relative `/` paths. Without it the controller discovers tests from `tests.include` and the naming preset. |
| `listImports` | no, but needed for reuse | Prints a JSON object `{"<file>": ["<imported file>", ...]}` of workspace-relative `/` paths. The controller hashes each file's import closure from it (ADR 0003). Every test the run uses must be a key of the graph, else reuse is off for every file (note "... is not in the import graph"), so list test files too. Edges may over-approximate (package or project level): a wider edge only makes the controller test more. A fallback "edges to every file" must point both ways, because closures follow edges forward only. A path that does not exist (Stryker.NET uses `.mutation/unresolved/<project>`) is a closure member that can never be read, which forces a re-test. |
| `run` | **yes** | Runs the tool and emits events (section 2). The only required command. |
| `cleanup` | no | Runs **exactly once on every path**: after a normal end, a cancel, a crash or a timeout. It must never discard work it did not create (it may restore build output the tool overwrote; it must not `git checkout` the user's tree). |

Other keys of the block:

- `events`: `stdout` (event lines on stdout, marked by `eventPrefix`) or `file` (NDJSON appended to
  `${eventsFile}`, read while the run goes). With `stdout` and no `eventPrefix`, every line is tool output
  and no event is read (`EventReaders.kt`, `StdoutEventReader`).
- `reportRoot`: the directory the report's file keys are relative to, when it is not the workspace root.
- `mutatesInPlace`: `true` when the tool rewrites source files. The controller then journals the target files,
  locks them in the editor, restores them on every exit, and allows one run at a time (`InPlaceGuard.kt`).
  An adapter that mutates copies (worktrees, schemata) declares `false`.
- `capabilities`: section 3.
- `env`: extra environment variables for every command; values are variable-expanded.
- `windows` / `unix`: per-OS overrides of any command or `env`, plus `executable`, which replaces `argv[0]` of
  every command whose first element names the same tool (for example `dart.bat` for `dart`).

Timeouts (`timeouts` in the workspace config) are enforced by the controller for `listTargets`, `describe`,
`listImports` and the whole `run`; on expiry the process tree is killed and `cleanup` still runs. The
per-mutant timeout is the adapter's job (`mutantTimeout`).

**Separators.** `${target}` is one path or a comma-separated list of files. `${tests}` is a `;`-separated
list of test files. `${mutants}` is a comma-separated list of mutant ids.

**Exit codes** are not interpreted for `run`: whether the run finished is decided by the `runFinished` event,
not the exit code. Each reference adapter uses its own conventions; document yours in the adapter README.

### Setup problems

An adapter says "the tool is installed but cannot work" with one message of the form
`BROKEN_INSTALL: <summary> (missing <pkg>). <detail>. Fix: <command>` (`(missing ...)`, the detail and `Fix:` are optional;
extra lines after it are kept as raw output). Two channels carry it: the stderr of a `describe` that exits non-zero, and a
`warning` event of a run that ends without `runFinished`. The Explorer then shows a red banner (message, detail, the fix
command to copy, Re-check, raw output under Show Details...) and disables every run action until a Re-check passes or a
run finishes. Use it only for setup, never for a failure the user's tests caused. StrykerJS is the reference: `describe`
resolves core's dependencies and the configured runner and checkers, and `run` maps `Cannot find package` failures.

### `describe`

Required field `adapter: {id, version}`. Optional: `tool` and `sdk` (`{name, version}`), `mutators` (the
effective set before any selection, or `null` when the tool cannot say; a `null` is fingerprinted as untracked, which always counts as a settings change, so an adapter that reports `null` can never reuse results), `inputs` (files whose change makes
the output stale), `inputGlobs` (globs whose matching files appearing or changing make it stale) and
`fingerprint` (a string map; each entry joins the run fingerprint as `describe.<key>`). The output is cached
until an input changes (`DescribeCache.kt`) and feeds the run fingerprint (`Fingerprint.kt`), which decides
whether results are Outdated and whether a file's result may be reused.

**`adapter.id` must equal the adapter folder name and the descriptor's `adapter` field.** The controller
uses the id to find the extracted adapter's `.adapter-version` stamp (`AdapterStamp.kt`) and to place
`${historyDir}` (`ToolHistoryDir.kt`). Nothing enforces the equality today; see the findings log.

## 2. Events

Event shapes are in `core/src/main/resources/schema/mutation-controller-protocol.schema.json`; the decoder is
`EventDecoder` in `controller/AdapterEvents.kt`. Every event is one JSON object on one line, with an optional
`protocolVersion` that must equal the controller's when present. An unknown `type` is logged and ignored; an
invalid event is logged and the run goes on; anything after `runFinished` is ignored with a warning.

The protocol schema is published at <https://rynasiewiczk.github.io/mutation-horde/schema/protocol/v1.json> (its
`$id`) and the config schema at <https://rynasiewiczk.github.io/mutation-horde/schema/config/v1.json>. Each is a
**contract major** (`CONTEXT.md`), numbered apart from the versions inside it: v1 covers `protocolVersion` 1 and 2
and `configVersion` 1 and 2. A published major never changes; any edit to the bundled schema, a description
included, is published as the next major beside the old ones. The protocol schema is open: an event, the `describe` output or a `listTargets` entry may carry
fields a later protocol adds, and the controller ignores them. The config schema is closed: an unknown config key is an
error (ADR 0006). The report schema is not republished; the protocol schema references the upstream
`http://stryker-mutator.io/report.schema.json`, so a validator outside the plugin registers that schema itself: it
is `mutation-testing-report-schema.json` in the npm package `mutation-testing-report-schema` 3.9.0.

| `type` | Required | Meaning |
|---|---|---|
| `planReady` | no | The mutants about to be tested, every one with status `Pending`, so the tree is built before any result. |
| `mutantStarted` | no | `{id}`: one mutant's test run started. Only for tools that test one mutant at a time. Never fabricate it. |
| `mutantTested` | no | `{file, mutant}`: one result as a full report-schema MutantResult, never `Pending`. Its `location`, `mutatorName`, `replacement` and `status` must match the final report. |
| `flakyTests` | no | `{names: [...]}`: the tests found flaky in the Unmutated test runs, each a `killedBy` id or that test's `testFiles` `name`. Several events are unioned; it changes no status and never makes the run partial. Older adapters send `warning` events reading `flaky test: <name>`, which are still parsed. |
| `warning` | no | `{message, source?}`: a problem that does not fail the run (an unknown mutator name, a stale ignore). A message starting `BROKEN_INSTALL:` is a **setup problem** (see below): when the run then ends without `runFinished`, the Explorer shows it instead of "no score". |
| `runFinished` | **yes** | `{report}`: the path of the final report, relative to the workspace root or absolute. Optional: `error`, `warnings`, `partial` and `partialReason`, and `unaudited` (a count of Stryker comment ignores an Audit run could not test). |

A run that ends without `runFinished` is **partial**: the results built from events are kept, marked partial,
and never become the shown score. Every failure path of `run` must therefore still emit `runFinished` when it
has a report to give, and should emit a `warning` saying what went wrong.

Declare `liveEvents` only if `mutantTested` arrives while the run goes (Stryker.NET does, through a loopback endpoint
for its real-time reporter, when the workspace turns the `liveEvents` answer on). An adapter that reads the tool's
report at the end may still emit `planReady` and every `mutantTested` before `runFinished`; the contract suite warns
when it does not declare `liveEvents`.

## 3. Capabilities

`Capability` in core `config/MutationConfig.kt`; the same list is the `capabilities` enum in
`mutation-controller.schema.json`. Declare a capability only if the adapter honours it. The gates live in
`config/ArgvRules.kt`, `controller/CommandRunner.kt`, `controller/MutationRunController.kt` and the run
configuration check (`runconfig/RunConfigCheck.kt`).

An adapter whose tool samples on its own (dart_mutant's `--sample N`, a count per file) does not declare `sample`: it
has no `${sample}` in `run`, and the controller still labels a run whose `run` command passes a raw `--sample N` as
sampled ("sampled (N/file)"). A sampled run is never the older run of the Newly survived delta.

| Capability | What the adapter promises | What it unlocks |
|---|---|---|
| `sample` | Mutates only `${sample}` mutants per target. | The sample field. `ArgvRules` rejects the config when `run` does not pass `${sample}`. |
| `nested` | Can include or exclude a target's subfolders. | The Nested field in the run configuration. No variable carries the choice to the adapter yet; see the findings log. |
| `testSelection` | Runs only `${tests}` against each mutant. Without it the controller takes the run to use every discovered test (`tests.include` minus excludes), records them as `tests` and seeds every closure with them. | The tests field and narrowed runs. |
| `liveEvents` | Emits `mutantTested` while the run goes. | Live tree updates. The contract suite fails a run that declares it and emits no `mutantTested`. |
| `fileTarget` | Accepts a comma-separated file list as `${target}`, and only paths: a run whose target names no file or directory under the workspace root is refused as a bad target before it starts (an adapter without `fileTarget` may be given any id). | Reuse (with `describe` and `listImports`), diff runs on files, Rerun Failed and Re-run this mutant by file. |
| `mutantTarget` | Accepts mutant ids as `${mutants}`. | Rerun by id (with `stableIds`) and Re-run this mutant. `ArgvRules` rejects `${mutants}` without it. See the rerun argv below. |
| `mutantTimeout` | Enforces a per-mutant timeout of `${timeout}` seconds. | The timeout field. `${timeout}` has a value only with it; the descriptor schema then requires `workspace.defaults.timeout`. |
| `stableIds` | Gives a mutant the same id on unchanged input. | Mutant keys by `id:<id>`, rerun by id. The contract suite runs twice and compares ids. |
| `ignores` | Honours ignore markers in source (`// mutation-ignore ...`, or the marker its descriptor describes: `ignoreMarkerDialect` for a built-in one, `ignoreMarker` in full). With `filterSource` `adapter`, put `ignoreMarkerFilter` (a string) on each mutant of your report; a mutant without it gets no Ignore... | Ignore... on a Survived mutant, and Audit Ignores. `audit` without `ignores` is a descriptor error. |
| `audit` | With `MUTATION_AUDIT=1`, tests ignored mutants and reports which ignores are no longer needed. | Audit Ignores. |
| `baselineRuns` | Runs `MUTATION_BASELINE_RUNS` Unmutated test runs before the mutation run and reports flaky tests. | The baseline runs field, and `baselineRuns` in the fingerprint. Without it the controller sets no `MUTATION_BASELINE_RUNS`. |
| `parallelJobs` | Runs `${jobs}` mutants at once without them disturbing each other. | The jobs field. Without it the controller removes every argv element using `${jobs}`, with the flag before it, and rejects `${jobs}` in `env`. |
| `changedLines` | With `MUTATION_CHANGED_LINES`, drops mutants outside the changed lines before testing. | Cheaper diff runs. Without it a diff run tests every mutant in the changed files, and the controller cuts the report afterwards. |
| `mutatorSelection` | With `MUTATION_MUTATORS`, applies the workspace's include/exclude globs over mutator names. | Mutator selection. The descriptor must then declare `mutatorSelection` as `generation` or `pre-test-filter` (section 5). |

**Rule for `baselineRuns`:** an adapter that declares it must load and pass the Unmutated-run cases in `adapters/contract/unmutated-run-cases.json` (`unmutated-run-cases.json`, one test per case in its own combine test). A case is `{name, runs: [{exitCode, outcomes}], expect: {green, flaky, warnings, failures, allCrashed}}`; outcomes map a test name to `passed`, `failed` or `notRun` (`notRun` equals absent), `null` means the run wrote no report; names compare and sort by UTF-16 code units. Warning wording is normative. Parse reports and decide `reported` outside the combine.

**Rerun signal (contract).** For Re-run this mutant, an adapter declaring `mutantTarget` finds the mutant in the
file named by the `MUTATION_RERUN` environment variable (section 4): JSON `{"id", "original", "flaky": [...]}`,
where `original` is the source text the mutant's span must still hold. A missing, unreadable or malformed file
is an error, never a whole-file run. The run argv no longer carries `--mutant`/`--original`/`--flaky`.

**Two rerun capability rules.** Both read `mutantTarget`, so keep them apart (`console/RerunCapabilities.kt`).
`singleMutant` (Re-run this mutant, through the `MUTATION_RERUN` file) needs only `mutantTarget`. `mutantIds`
(Rerun Failed and Run Survivors with several ids, through `${mutants}` in the run argv) needs `mutantTarget` and a
run argv that uses `${mutants}`. Applying the second rule to the first turns every Re-run this mutant into a
whole-file run.

**Capability names.** A capability's name in the config and a descriptor is `Capability.wireName`, read from its
`@JsonProperty`; code never retypes the string. `config/ArgvRules.kt` is the gate that refuses `${timeout}` and
`${mutants}` in an argv unless the adapter declares `mutantTimeout` / `mutantTarget`.

**Audit verdict (contract).** In an Audit run (`MUTATION_AUDIT=1`) every mutant an ignore covers carries two
optional report fields, on `mutantTested` and in the final report (the report wins):
- `auditVerdict`: `noLongerNeeded` (Killed), `stillNeeded` (Survived), `uncovered` (NoCoverage) or `inconclusive`
  (CompileError, RuntimeError, Timeout, Ignored, and a Killed the adapter cannot confirm). A Pending mutant has none.
  With `MUTATION_TESTS_NARROWED=1` a Survived mutant is `inconclusive`: the tests were narrowed by hand, so a
  survivor proves nothing. A Timeout still counts as detected for the score.
- `auditIgnore`: the ignore's id, an inline marker's `<path>:<line>` (workspace-relative, `/`) or a config rule's
  id built from its file and content (not its index), so it stays the same across runs.

The controller groups mutants by `auditIgnore` and takes the strongest verdict per ignore: `stillNeeded` >
`inconclusive` > `uncovered` > `noLongerNeeded`. An unknown `auditVerdict` value is read as `inconclusive` with one
warning per run. An older adapter that sends neither field is still read by its `statusReason` text, grouped by
marker line; that fallback stays until `protocolVersion` 2. The fields are ignored outside an Audit run.

## 4. Variables and environment

### Argv variables

Expanded in every command and `env` value by `config/Variables.kt` (`Variables.KNOWN`). `${env:NAME}` reads
an environment variable; `$${` is a literal `${`. An unknown name is a config error.

The wizard expands a descriptor's templates with one `wizard/DescriptorTemplate`: `${name}` is replaced from the
answers (an unknown name is an error, listed by `unknownVariables`), `$${x}` stays `${x}` in the generated config for
the runtime to expand and is literal in a prerequisite argv, and on Windows the first element of an argv gets `.exe`
only where the descriptor names `windows.executable`.

| Variable | Value |
|---|---|
| `${projectRoot}` | The project root. |
| `${configDir}` | The folder of the config file that holds the command. |
| `${workspaceRoot}` | The workspace root; also the working directory. |
| `${os}` | `windows`, `mac` or `linux`. |
| `${target}` | The run's target: a folder or file, or a comma-separated file list. |
| `${tests}` | The selected test files, `;`-separated. |
| `${sample}` | Mutants per target, for `sample`. |
| `${timeout}` | Per-mutant timeout in seconds, only with `mutantTimeout`. |
| `${jobs}` | Parallel jobs, only with `parallelJobs`. |
| `${mutants}` | Mutant ids, comma-separated, only with `mutantTarget`. |
| `${reportPath}` | Where the controller wants the final report written. |
| `${eventsFile}` | The NDJSON file for `events: file`. |
| `${historyDir}` | A per-adapter, per-workspace directory for state the tool keeps between runs, at `.mutation/history/<adapter id>/<workspace>/data`; emptied when the run fingerprint changes (`ToolHistoryDir.kt`). Set only when a command uses it. |

Descriptor templates may also use `${adapterDir}` (the extracted adapter, written as
`${workspaceRoot}/.mutation/adapters/<adapter>`) and `${answer:<id>}` (a wizard question's answer).

### What the config may run

Commands come from the committed `.mutation-controller.json`, which is reviewed with the repo, and only after the
user trusts the project. Two rules keep a checked-out repo from running something nobody saw:

- `.mutation-controller.local.json` is not reviewed, so it may not set `prepare`, `listTargets`, `describe`,
  `listImports`, `run` or `cleanup` (also inside `windows` / `unix`), an OS override `executable`, or `adapter.env`.
  It keeps machine paths and run defaults such as `timeout` and `sample`. A config that breaks this fails to load.
- `${env:NAME}` is not allowed in `argv[0]`: the environment may not choose the program. Later elements may use it,
  and the console shows such a value as `${env:NAME}`, never its content.

A prerequisite probe (`command` in the descriptor) runs before the project is trusted, so its `argv[0]` is a program
on `PATH`, never `${workspaceRoot}`, `${adapterDir}`, `${projectRoot}`, `${configDir}` or a relative `./mvnw`
(`ExecutionPolicy.isRepoRelative`). Until the project is trusted no other command from the config runs at all.
The console prints each command's expanded command line before it starts.

Both rules, the trust gate and the refusal sentences (one per reason: run, discovery, setup command, reading tests)
live in `ExecutionPolicy` (`core/.../run/ExecutionPolicy.kt`); the config loader validates the same rules at load
time through it.

### Environment variables the controller sets

Set by `CommandRunner.expand` (constants in `CommandRunner` and `MutatorEnv`). The controller-only ones are
stripped from the inherited environment first, so a stale copy never reaches a command.
A name in this table set in `adapter.env` is dropped before expansion (letter case ignored), with one run warning naming it, so a
workspace cannot override what the controller decides.

| Variable | When | Value |
|---|---|---|
| `MUTATION_NESTED_ROOTS` | other workspaces' roots lie inside this one | Newline-separated workspace-relative `/` paths. An adapter that walks its root skips these trees. |
| `MUTATION_AUDIT` | audit run, adapter declares `audit` | `1`. |
| `MUTATION_TESTS_NARROWED` | audit run over tests the user narrowed by hand, adapter declares `audit` | `1`. A Survived mutant then gets `auditVerdict: inconclusive`. |
| `MUTATION_CHANGED_LINES` | diff run, adapter declares `changedLines` | Absolute path of a JSON file `{"<path>": [[start, end], ...]}`, 1-based inclusive lines (`ChangedLines.kt`). |
| `MUTATION_MUTATORS` | a selection is configured, adapter declares `mutatorSelection` | JSON `{"include": [globs], "exclude": [globs]}`; exclude wins. |
| `MUTATION_RERUN` | single-mutant run, adapter declares `mutantTarget` | Absolute path of a temp JSON file `{"id", "original", "flaky": []}` naming the mutant to run; deleted when the run ends. |
| `MUTATION_BASELINE_RUNS` | the workspace sets `baselineRuns`, adapter declares `baselineRuns` | Unmutated test runs per shard or run (dart_mutant, PIT and Stryker.NET honour it). |

## 5. The final report

The file `runFinished` names is a
[mutation-testing-report-schema](https://github.com/stryker-mutator/mutation-testing-elements) 3.9.0 document
(vendored at `core/src/main/resources/schema/mutation-testing-report-schema.json`), with the protocol's extra
rules (`$defs/adapterReport`, `ContractSuite`):

- `schemaVersion` `1` or `2`.
- File keys are workspace-relative `/` paths: no leading `/`, no drive letter, no `\`.
- No `Pending` mutant.
- `files[*].source` is required, and every mutant location lies within it.
- Mutant ids are unique.

Optional fields the controller uses: `testFiles` (feeds the Per-test view, learned discovery and the Confirm re-run's covered set: when any `coveredBy` id of a mutant is unlisted, the re-run falls back to the related tests or the full test set), `coveredBy`
and `killedBy` on each mutant (`report/TestMatrix.kt`), and `statusReason` (shown with the status). The controller's
"killed only by flaky tests" decision resolves each `killedBy` id to a test name through `testFiles` and matches that
name against the flaky set, so an adapter that reports `killedBy` without listing the test in `testFiles` is never
judged flaky-killed.

**Scoring** (`report/Score.kt`, as mutation-testing-metrics defines it): Killed and Timeout are detected,
Survived and NoCoverage undetected, CompileError and RuntimeError invalid, Ignored left out. A score with an
empty denominator is no score, never 0 or 100.

Status mapping in the reference adapters:

| Tool outcome | PIT (`listener/.../Statuses.java`) | Stryker.NET | dart_mutant |
|---|---|---|---|
| killed | `KILLED` → Killed | Killed | a failed or errored test → Killed |
| survived | `SURVIVED` → Survived | Survived | Survived |
| not covered | `NO_COVERAGE` → NoCoverage | NoCoverage; Ignored ("not covered by the selected tests") in a run narrowed to selected tests | from lcov |
| timeout | `TIMED_OUT` → Timeout | Timeout | Timeout |
| does not compile | `NON_VIABLE` → CompileError | CompileError | compile failure → CompileError |
| runner failure | `MEMORY_ERROR`, `RUN_ERROR`, other → RuntimeError | leftover Pending → RuntimeError | other runner failure → RuntimeError, last 20 lines in `statusReason` |
| skipped by the tool | `EQUIVALENT` → Ignored | Ignored, keeping Stryker's reason | - |

**Mutator selection.** `generation`: the tool is told which mutators to use, so an excluded mutant is never
generated (PIT). `pre-test-filter`: the tool generates every mutant and the adapter drops an excluded one
before its tests run and never reports it (dart_mutant, Stryker.NET). Either way, a glob that matches nothing
is a `warning`, never a failure.

## 6. The adapter descriptor

A descriptor tells the Configuration wizard how to detect, check, extract and configure one adapter. Schema:
`core/src/main/resources/schema/adapter-descriptor.schema.json`; loader and extra validation:
`AdapterDescriptors.parse` in core `wizard/AdapterDescriptor.kt`. Examples:
`core/src/main/resources/adapters/*.json`. One adapter folder may have several descriptors (PIT:
`pit-gradle`, `pit-maven`); they must extract the same files.

### Top-level fields

| Field | Required | Meaning |
|---|---|---|
| `$schema` | no | Relative path to the schema, for editor support. |
| `descriptorVersion` | yes | Always `1`. |
| `id` | yes | The descriptor id (`pit-gradle`), `^[a-z][a-z0-9_-]*$`; listed in `adapters/index.json`. |
| `displayName` | yes | Shown in the wizard. |
| `adapter` | yes | The adapter folder under `adapters/`, `^[a-z][a-z0-9_]*$`; equal to the id `describe` reports. |
| `markers` | yes | File names or single-segment globs (`*.sln`) whose presence proposes a folder as a workspace root. |
| `fallbackMarkers`, `suppressedBy`, `rootStrategy` | no, together | When no marker applies: candidate folders, what withdraws a candidate, and how candidates become one root (`commonAncestor`). |
| `skip` | no | Rules withdrawing a marker match: `files` to search, a regex `pattern`, a `reason`, and `ancestors` to search parent folders too. |
| `mutatorSelection` | with the capability only | `generation` or `pre-test-filter` (section 5). Required with `mutatorSelection` in `capabilities`, forbidden without. |
| `gitignore` | no | Folder names ending in `/` that the tool writes when run by hand; the wizard adds them to `.gitignore`. |
| `verifySetup` | no | Commands (`command`, optional `windows.executable`) the wizard's verification runs before `prepare` and `describe`, in a trusted project only. Optional `whenFiles` (run only if one exists in the workspace root) and `unlessFiles` (skip if any exists) pick a command by lockfile. |
| `extract` | yes | `include` and `exclude` globs of the adapter files copied into the project, and `buildOutput` globs that are never bundled, extracted or hashed. No `include` may lie inside `buildOutput`. |
| `prerequisites` | yes | What must be present before a run (below). |
| `questions` | yes | Extra answers the template needs (below); may be empty. |
| `workspace` | yes | The workspace config template (below). |

### Adapter properties in `workspace.adapter`

Optional keys besides `run`, `mutatesInPlace` and `capabilities`:

| Key | Meaning |
|---|---|
| `mutantRunMutatesInPlace` | Boolean. Whether a single-mutant run edits source in place, so it is journalled, locks the editor and is restored. Absent = the value of `mutatesInPlace`. dart_mutant sets `true` with `mutatesInPlace: false`. |
| `exclusiveRun` | Boolean. Only one run of the workspace at a time (PIT's shared build output). Any in-place or single-mutant run is exclusive anyway; a second run is refused as Busy. |
| `ignoreMarkerDialect` | `mutation-ignore` (default), `pit`, `stryker` or `stryker-js`: the comment Ignore... writes. `pit` uses the PIT mutator id; `stryker` writes `// Stryker disable once <Type>`; `stryker-js` writes `// Stryker disable next-line <mutatorName>: <reason>`, the form StrykerJS reads (`disable once` is Stryker.NET's). Shared cases: `adapters/ignore_marker_dialect_cases.json`. |
| `ignoreMarker` | Object (needs `configVersion` 2; wins over `ignoreMarkerDialect`). The marker described in full: `commentPrefix` (the comment up to the filter), `reasonSeparator` (between filter and reason), `filterSource` (`diff`, `mutatorId` or `adapter`), `filterRequired` (default false), `forbiddenChars` (a filter may not contain them; must cover the separator's characters and line breaks) and `whitespace` (`none`, default, or `inner`). Short-hand names map to built-ins: `mutation-ignore` = `// mutation-ignore next-line`, ` : `, `diff`; `pit` = same prefix, `mutatorId`; `stryker` = `// Stryker disable once`, ` : `, `adapter`, required; `stryker-js` = `// Stryker disable next-line`, `: `, `mutatorId`, required. With `filterRequired`, a mutant whose filter is missing or holds a forbidden character is shown in the Explorer but Ignore... is disabled, with the reason. `ignoreMarkerFilter` on a mutant is optional and additive: older plugins ignore it (ADR 0005). |
| `minAdapterVersion` | Dotted numeric string. The run is refused (config problem, CLI exit 1) when `describe`'s `adapterVersion` is older or unreported; compared per segment as numbers, `-SNAPSHOT` ignored. |

### Prerequisites

Each has `id`, `kind`, `description` and `hint` (the exact command or build-file snippet that satisfies it),
plus an optional Install hint and `satisfiedBy`:

- `kind: tool`: `command` prints the version, `versionPattern`'s first group captures it (the loader rejects a
  pattern without a group), optional `minVersion`, `fallbackCommands` tried in order, `windows.executable`,
  and `timeoutSeconds` for a slow version command.
- `kind: file`: `path` must exist under the workspace root.
- `kind: buildFileContains`: the first existing file of `files` must match `pattern`.
  With `versionPattern` (first group is a version in that file) and `minVersion`, an older version is Too old; a file
  that matches `pattern` but names no version is missing. A listener or Maven wrapper version is checked this way.
- `supported` (on `tool` and on `buildFileContains` with a `versionPattern`): `{"from": "1.30.0", "before": "1.31.0",
  "label": "1.30.x"}` is the tool range the adapter is tested with, `from` inclusive and `before` exclusive. A version
  outside it only warns in the prerequisite guide (status stays OK) and never blocks a run. `minVersion` marks
  versions that cannot work at all as Too old in the guide; no run-time check reads either yet.
  `refuseOutsideMajor` (boolean, default false, off in every bundled descriptor; set it to `true`) makes a version whose major differs
  from `from`'s major `Unsupported` instead of a warning. The guide flags it; the controller does not refuse the run on it, so setting the flag
  changes only the guide. The StrykerJS adapter refuses a different major itself (see its README). A different minor of the same major still
  only warns. A range that spans majors (from 8.5, before 9.2) flags 9.3 as another major although 9.x is partly
  supported; major 0 never differs (0.5 and 0.9 share it). The PIT descriptors state the bundled listener version in
  several places; `PitDescriptorTest` fails when any differs from the listener's `build.gradle.kts`.
- `install` (the Install hint): `docs` (an `https://` link) and/or `command` (argv), optional
  `windows.executable`, and `runBy`: `user` or `wizard`. Only a project-local, idempotent command may be
  `runBy: wizard`; installing a tool or SDK is always `user`.
- `satisfiedBy: setup`: a `verifySetup` command creates it, so it is not reported missing before setup. The
  loader rejects it when there is no `verifySetup`.

### Questions

`id`, `type` (`text` or `choice`), `label`, optional `default`, `choices`, `defaultFrom` (`file` path or glob
and `pattern` whose first group prefills the answer) and `askOnlyIfFound` (ask only when `defaultFrom` finds a
value). The template reads an answer as `${answer:<id>}`.

### The workspace template

The workspace config the wizard writes, minus `name` and `root`. `workspace.adapter` needs `run`,
`mutatesInPlace` and `capabilities`; `workspace.tests` needs `preset` (a naming preset from
`core/src/main/resources/presets/naming.json`, listed again in the `preset` description of
`mutation-controller.schema.json`). `defaults` holds run options; with `mutantTimeout`,
`workspace.defaults.timeout` is required, and without it `timeout` is forbidden. Every `${...}` must be a known variable, `adapterDir`, `env:...` or a declared
answer; the loader rejects anything else.

### Bundling and what the wizard writes

`./gradlew :core:bundleAdapters` (`core/build.gradle.kts`, helper `buildSrc/src/main/kotlin/AdapterBundle.kt`)
zips each adapter folder's git-tracked files, minus `buildOutput`, test folders and build folders, into the
plugin's resources. A descriptor's version is the tree hash of exactly the files it extracts. On Finish the
wizard writes:

- `.mutation/adapters/<adapter>/` with the extracted files and an `.adapter-version` stamp;
- the `gitignore` entries in the project's `.gitignore`;
- `.mutation-controller.json` (committed) and `.mutation-controller.local.json` (local), last, so a config
  never points at an adapter that is not there yet.

## 7. Tests an adapter needs

- **Native unit tests** in the adapter's own language and test framework, at 80% coverage or more.
- **The contract suite.** `ContractSuite` (core `protocol/ContractSuite.kt`) drives an adapter command by
  command and checks: `listTargets` and `describe` output shapes, every event against the schema, a
  `runFinished` with a valid report, report locations inside `source`, unique ids, no planned mutant missing
  from the report, no `mutantStarted`/`mutantTested` id unknown to the report, no duplicate `mutantTested`,
  `mutantTested` agreeing with the report, `liveEvents` honoured, `stableIds` held over two runs, and the
  target files restored after `run` and after `cleanup` when `mutatesInPlace`.
- **A per-adapter contract test class**, `@Tag("adapter")`, in
  `ui/src/test/kotlin/pl/rynasiewicz/mutationtesting/adapters/` (see `StrykerNetAdapterContractTest`). It runs
  the real tool on a fixture project, skips when the toolchain is missing, and is run by
  `./gradlew adapterContractTest` from `ui/`, not by `./gradlew test`. The config-driven driver there
  (`ConfigDriver`) has limits; see the findings log.
- **Wizard fixtures** under `core/src/test/resources/wizard-fixtures/<descriptor id>/<case>/` (a `project/`
  tree and `expected.json`). `WizardFixturesTest` requires a fixture for every bundled descriptor.
  `WizardFixtureVerificationTest` (`@Tag("adapter")`) takes each fixture through the whole wizard for real:
  generate, write, extract, then `verifySetup` and `prepare`. No Gradle task runs it today; see the findings
  log.
- **Guards that must stay green:** `HardCodedScanTest` (no path, command, number, pattern or template literal
  in controller code, so no per-adapter literal either) and `HeadlessBoundaryTest` (core and cli import nothing
  from the IntelliJ Platform), both in `ui/src/test/kotlin/pl/rynasiewicz/mutationtesting/scan/`.
- **Hard-coded descriptor lists.** Some core and ui tests list every bundled descriptor or adapter by name.
  Find them by searching `core/src/test` and `ui/src/test` for an existing descriptor id such as
  `stryker-net` or `pit-gradle`, and add the new one.

### Definition of done for an adapter track

- `./gradlew :ui:adapterContractTest` green on the adapter's fixture against the real tool.
- `WizardFixtureVerificationTest` green on the new descriptor's fixtures (run it by hand until the findings-log
  entry about it is fixed, and say how it was run).
- Native adapter unit tests at 80% coverage or more.
- `./gradlew test` (from the repository root) green, `AdapterAuthoringGuideTest`, `HardCodedScanTest` and
  `HeadlessBoundaryTest` included.
- A clean `mutation-plugin-reviewer` pass on the whole track's diff.

## 8. Controller changes

An adapter track may change the controller or a schema only as a **generic, adapter-neutral extension**,
recorded by updating ADR 0001. A gap that is not such an extension goes into
[`known-issues.md`](known-issues.md) rather than
being fixed in the adapter's track. When you change a schema, the capability enum, the `MUTATION_*` variables,
the argv variables, the event decoder, the rerun argv or the descriptor validation, update this guide in the
same track; `mutation-plugin-reviewer` checks for it.

## 9. Known quirks

Gaps in the controller that an adapter author can trip over are listed, with evidence, in
[`known-issues.md`](known-issues.md). The adapter READMEs under `adapters/` record the quirks that matter per tool.

## 10. Compatibility and versions

The rules a published adapter can rely on ([ADR 0005](adr/0005-mutation-contract-compatibility.md), release spec 18).
Each plugin release states what changed for adapters in its `CHANGELOG.md` section, under **Adapter contract**:
Protocol, Config, Report schema and Mutant ids, each "no change" or the change plus its migration.

- **N/N-1.** A plugin release supports the current `protocolVersion` (N) and the previous one (N-1). An N-1 adapter
  runs, with a deprecation notice. Support for N-1 ends when N+1 ships, which is a major plugin release.
- **Additive-only within a version.** Within one `protocolVersion` a change may only add optional fields or
  messages. Removing something or changing its meaning needs a protocol bump. Both sides ignore unknown fields:
  the published protocol schema is open, so emitting a field a later protocol defines does not break an older
  plugin.
- **Newer than known is refused.** An adapter declaring a newer `protocolVersion`, or a config with a newer
  `configVersion`, is refused with an "update the plugin" message; an older config is migrated in memory and the
  plugin offers the rewrite with a diff, never silently.
- **The `stableIds` promise.** An adapter that declares `stableIds` keeps mutant ids and mutator names stable for
  unchanged input within its own major version. Renaming them is a breaking change of the adapter (its major
  version), not a protocol bump. The Newly survived delta resets on a major version change of a `stableIds`
  adapter, on any version change of an adapter without it, and on any tool version change; reuse is refused on any
  adapter or tool version change, minor ones included.
- **Deprecation window.** A protocol or config feature is deprecated in a minor plugin release: the changelog
  announces it and a run-time warning names the version that removes it. It is removed no earlier than the next
  protocol major.
- **Published schemas never change.** The protocol and config schemas are published per contract major
  (section 2). Any schema edit, an additive field or a description included, publishes the next major beside the
  old ones; the bundled schema is always the newest major (`PublishedSchemasTest`).
