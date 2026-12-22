---
status: accepted
---

# Mutation testing controller: tool- and language-agnostic, configuration-driven

## Context

Mutation tools differ in language, build system, report format, process model and how they select tests. A
plugin bound to one tool, one language, one shell and one project layout, with paths, commands and patterns as
literals in code, cannot be published: none of those bindings hold in other projects. Its results view would
also lack what the IDE's own test runner gives every language: filters, history, Rerun Failed, export and
Run-window integration.

## Decision

### The plugin is a controller

It knows only file paths, line/column ranges, globs and argv commands. It never parses source and never depends
on a language plugin. Tool, language, shell and OS knowledge lives in adapters or configuration.

### Adapter contract

- **Commands.** `prepare`, `listTargets`, `run`, `cleanup` as argv templates; only `run` is required.
- **Events.** `run` emits newline-delimited JSON events on prefixed stdout lines or into `${eventsFile}`:
  - optional `planReady{mutants}` (report-schema mutants with status `Pending`);
  - optional `mutantStarted{id}` (sequential tools only; concurrent tools omit it rather than synthesise it);
  - `mutantTested{file, mutant}` (one full report-schema `MutantResult`);
  - optional `warning{message, source?}`, a problem the run reports without failing it (an invalid or stale
    ignore rule or marker), sent before `runFinished`;
  - optional `flakyTests{names}`: flaky test names, each a `killedBy` id or that test's `testFiles` name. Several
    events in one run are unioned; the history entry stores the sorted, unique names. The `flaky test: <name>`
    warning text is also read, and a name sent both ways counts once;
  - `runFinished{report}`, optionally with `partial`, `partialReason` (ADR 0004) and `unaudited: N`.
- **Mutant identity.** A mutant's event id equals its report id within a run. Across runs it is keyed by report
  id only when the adapter declares `stableIds` (no bundled adapter does: PIT ids are stable only for unchanged
  bytecode), else by file, mutator, replacement, line text and ordinal (the composite key), which survives edits
  elsewhere in the file.
- **Capabilities gate the UI.** Each feature that needs adapter support is offered only when the descriptor
  declares the capability. Capabilities are static per descriptor.
- **Versioning.** The contract is versioned by `protocolVersion` and published as a JSON Schema. Compatibility
  rules are ADR 0005. Two tiers: Basic (final report only) and Live (per-mutant events).
- **`describe`.** May carry an optional `fingerprint` map (string to string) for run inputs the adapter resolves
  itself (for example test-project sets and target framework); each entry joins the run fingerprint as
  `describe.<key>`. An optional `inputGlobs` list (workspace-relative globs) makes the cached description stale
  when the set or content of matching files changes. `adapter.minAdapterVersion` in the descriptor names the
  oldest `describe` `adapter.version` a workspace works with; a run whose adapter reports an older version, or
  none, does not start, and the message names both versions.
- **Setup problems.** When `describe`'s stderr, or a crashed run's `warning` event, starts with
  `BROKEN_INSTALL:`, the Explorer shows the problem and blocks every run action until a Re-check passes or a run
  finishes; a crashed run reports it instead of "no score". The format is in `docs/adapter-authoring.md`.

### Variables the controller sets

`CONTROLLER_ENV` is the set of environment variables only the controller sets. An inherited copy is removed from
every command the controller does not set it for, and a test fails when a new `*_ENV` constant is missing from it.

- `MUTATION_NESTED_ROOTS`: the newline-separated `/` paths, relative to `${workspaceRoot}`, of other workspaces'
  roots inside this one; set only when there are any. Workspace roots may nest when their adapters mutate
  disjoint file extensions. An adapter that walks its root should skip those trees; ignoring the variable stays
  valid. A file belongs to the deepest workspace whose source or test globs claim it.
- `MUTATION_AUDIT=1`: an Audit run, only for an adapter declaring `audit`.
- `MUTATION_TESTS_NARROWED=1`: an Audit run over hand-narrowed tests, only for an adapter declaring `audit`.
- `MUTATION_RERUN`: names a file holding `{"id","original","flaky":[...]}` for a single-mutant run (Re-run this
  mutant, Confirm re-run), only for an adapter declaring `mutantTarget`. A malformed, missing or unreadable file
  is an adapter error with a non-zero exit, never a whole-file run.
- `MUTATION_BASELINE_RUNS`: how many unmutated test runs detect flaky tests, only for an adapter declaring
  `baselineRuns`; without the capability the setting is not in the run fingerprint.
- `MUTATION_CHANGED_LINES` and `MUTATION_MUTATORS`: the changed lines of a diff run and the mutator selection.

### The final report is authoritative

It replaces the event-built tree by mutant id. Mutants seen only in events stay visible as "lost" and the mismatch
count is reported. A run without `runFinished` is partial and excluded from scores and history. A mutant whose
live form differs from the final report is not re-sent; the run warns and the report wins.

### Report format and score

Stryker's mutation-testing-report-schema is the report format and status vocabulary. StrykerJS, Stryker.NET,
Stryker4s and dart_mutant write it; PIT reaches it through conversion, with an explicit status mapping, so a PIT
run's score can be lower than PIT's own. Score and thresholds use Stryker's definitions: NoCoverage counts against
the score; CompileError, RuntimeError and Ignored do not count.

A run narrowed to related tests (non-empty `tests`) scores against those tests only: a mutant covered solely by
unrelated tests is NoCoverage under PIT (its test filter removes every covering test), while dart_mutant may
report it Survived. Such scores mean "untested by related tests", not "untested code".

Adapters own their tool's quirks: each hands over a report that validates against the report-schema version the
controller pins (`schemaVersion` 1 or 2, no Pending mutants) with workspace-relative `/` paths.

### Ignores and audit runs

- **Capability `ignores`.** The adapter reads `mutation-ignore.json` rules and inline markers and matches every
  mutant against them. A matched mutant is reported `Ignored` with `statusReason`
  `<reason> (ignored by <source>)` and is left out of the score. A tool whose own filters cannot express a rule
  may test the mutant and relabel it Ignored, with the original status in the reason. The Ignore... action,
  stale-ignore warnings and the Audit run need `ignores`.
- **Malformed rules file.** A `mutation-ignore.json` that is not JSON, or not `{"rules": [...]}`, fails closed:
  one `warning`, no rule applied, and the run is Partial, since its score is not the one the user's ignores would
  give. A single invalid rule is only a warning; the other rules still apply.
- **Marker dialect.** `adapter.ignoreMarkerDialect` is the comment the Ignore... action writes:
  `mutation-ignore` (default, `// mutation-ignore next-line` with a diff filter), `pit` (the same with a PIT
  mutator id), `stryker` (Stryker.NET's `// Stryker disable once <Type> : reason`) or `stryker-js`
  (`// Stryker disable next-line <mutatorName>: <reason>`). A mutator with no valid marker gets no Ignore... action.
  A descriptor or config may describe its own marker instead (ADR 0006). The controller writes the marker; it
  never decides whether a mutant is ignored.
- **Capability `audit`.** In an Audit run the adapter still matches ignores but tests every mutant. A descriptor
  declaring `audit` without `ignores` is refused. Each mutant an ignore covers gets `auditVerdict` and
  `auditIgnore` (the ignore's id: a marker's `<path>:<line>` or a config rule's content-based id):

  | Status | `auditVerdict` |
  |---|---|
  | Killed, confirmed by a live result | `noLongerNeeded` |
  | Killed with no live result (a tool that counts compile errors as Killed) | `inconclusive` |
  | Survived | `stillNeeded`, or `inconclusive` when the tests were narrowed |
  | NoCoverage | `uncovered` |
  | CompileError, RuntimeError, Timeout, Ignored (with a warning) | `inconclusive` |
  | Pending | none |

  A verdict is advice to delete an ignore and needs stronger evidence than the score; the per-mutant timeout is
  sensitive to `jobs`, so a Timeout is `inconclusive` while the score keeps counting it detected. Per ignore the
  strongest evidence wins: `stillNeeded` > `inconclusive` > `uncovered` > `noLongerNeeded`. An unknown
  `auditVerdict` is `inconclusive` with one warning per run; the field is ignored outside an Audit run. A report
  without the fields (an older adapter or older history) is still classified by its reason text
  (`ignore <source> no longer needed` / `still needed` / `(timed out, not proven)`); the two paths can disagree on
  a Timeout.
- **Audit history.** The history entry is flagged `audit` and the fingerprint carries `run.audit`. An Audit run
  never gives the shown score, a staleness baseline or run-to-run changes. `runFinished.unaudited` counts ignores
  the run could not test (a tool's own comment ignores); the Explorer then shows "N not audited" and never claims
  every ignore is still needed.

### In-place mutation is guarded by the controller

An adapter that rewrites source declares `mutatesInPlace`; `adapter.mutantRunMutatesInPlace` (default: the value
of `mutatesInPlace`) says whether a single-mutant run does. The controller journals a snapshot of the target files
before `run`, restores only the changed ones after a cancel, crash or timeout (or at the next project open after
an IDE crash), keeps target files read-only during the run and never overwrites a user's saved change. A run that
needs the workspace to itself (in place, a single-mutant run, or an adapter declaring `adapter.exclusiveRun`
because its runs share build output) is refused as Busy while any other run of the workspace goes, and keeps
others out while it does, whatever `concurrency.parallelRuns` says. `cleanup` never discards work it did not
create.

### Flaky tests

A flaky test never changes a status or makes a run partial, unless the tool itself fails on it (PIT's green-suite
check ends the run Partial; the `flakyTests` event is still sent). The default number of baseline runs is per
adapter.

### Results view

Adapters emit JSON, not TeamCity service messages; the controller converts, keeping adapters usable by other
front-ends. The platform's SMTRunner console (`com.intellij.execution.testframework.sm`) is the results view: run →
root, source file → suite, mutant → test. Statuses map to passed / failed / ignored through a configurable
`statusMap` (default: NoCoverage failed, so untested code shows red); `statusMap` is presentation only and never
changes the score. This gives the live tree, filters, sorting, Rerun / Rerun Failed, test history, export and
Run-window tabs at the cost of one converter. The Mutation Explorer tool window covers what SMTRunner lacks:
targets before a run, history, survivors and ignores. A run's `warning` events are stored on its history entry and
shown there.

### Everything is configuration

Layers, later wins: built-in defaults → `.mutation-controller.json` (committed, relative paths) →
`.mutation-controller.local.json` (gitignored) → run configuration → per-run dialog. `${…}` variables; argv commands
launched without a shell; `windows` / `unix` overrides; a JSON Schema registered with the IDE; no secrets, only
`${env:NAME}` references; nothing runs in an untrusted project.

The Settings page writes only `.mutation-controller.local.json`, and only `defaults/timeout`, `defaults/jobs` and
`defaults/sample` of a workspace the committed file names. A local timeout changes the fingerprint, so earlier
history reads stale; a local sample marks every run partial; a local `jobs` can move timeout classification. Each
is honoured only for an adapter declaring the matching capability (`mutantTimeout`, `parallelJobs`, `sample`); for
any other adapter the Settings page does not offer it and the run check reports a configured value.

### History, timeouts and discovery

- The controller owns run history, built from final reports, with configurable retention.
- The controller enforces the `listTargets` and whole-run timeouts; the per-mutant timeout is passed to adapters
  declaring `mutantTimeout`. The whole-run timeout is the backstop, followed by snapshot restore and `cleanup`.
- Default related-test discovery when an adapter has no `listTargets`: globs, then naming patterns from config,
  then mappings learned from reports' `coveredBy` / `killedBy` and `testFiles`. An adapter with `listTargets`
  prints one entry per file and folder with its related tests; a target with none shows "no related tests".
- Plain test runs are out of scope: each language's own IDE test runner covers them.

### Distribution

- IntelliJ Platform only, built against a platform version, cross-platform, published on the Marketplace.
- The plugin bundles the reference adapters (`adapters/`). The configuration wizard extracts the chosen one into
  the project under `.mutation/adapters/<adapter>/`, committed, with a `.adapter-version` stamp (bundled version
  plus a hash of every extracted file). That hash joins the run fingerprint, so a changed adapter makes prior
  results `CONFIG_CHANGED`.
- Compiled adapter parts ship prebuilt: the PIT listener jar is extracted in Maven repository layout under
  `.mutation/adapters/pit/`, reaching Gradle builds through a committed init script (`-I`) that only adds it to the
  `pitest` configuration, and Maven builds through `-Dmaven.repo.local.tail` (Maven ≥ 3.9). Nothing is written to
  `~/.m2`. Only the current listener version is bundled.
- Descriptors declare a supported tool range; the Prerequisite guide warns outside it.
- Target state, deferred: adapters published as ecosystem packages (pub, Maven Central), so the wizard adds a
  dependency instead of extracting files.
- The wizard keeps no per-adapter code. The descriptor schema carries marker globs, a fallback without a primary
  marker (`fallbackMarkers`, `suppressedBy`, `rootStrategy: commonAncestor`), `extract.buildOutput`, tool
  prerequisites with `fallbackCommands` tried in order until one prints a version, questions with a glob
  `defaultFrom.file` and `askOnlyIfFound`, and `gitignore` folders the wizard adds.

### Network

An adapter that hosts a Live-event endpoint for its tool listens on loopback only, enables no reporter that sends
data over the network, and forces an environment proxy on a closed loopback port with loopback exempt, so any call
to another host fails. A test suite that calls external hosts is not supported with Live events (fail closed).

## Considered

- **MSP as the sole contract:** rejected; it returns no final report. An MSP transport bridged into the
  contract's events remains possible; `listTargets` is named apart from MSP's `discover`.
- **TeamCity service messages from adapters:** rejected; they would tie adapters to one front-end.
- **Per-adapter code in the controller or wizard:** rejected; every new tool would be a core change.

## Consequences

- Adding a tool means writing an adapter and a descriptor, not changing the controller. At least two adapters in
  different ecosystems share the contract tests, so the contract is tested by more than one ecosystem.
- An adapter whose tool writes no `coveredBy` keeps its own `listTargets`.
- SMTRunner's main entry points are not internal API, so the Plugin Verifier is a check, not the main risk. The
  risks are feeding the console from an events file, Rerun Failed with a custom run profile, tree performance at
  thousands of mutants and the inverted "passed = killed" reading. `verifyPlugin` runs in CI on every pull
  request, one job per IDE (IntelliJ IDEA 2025.3 and newest, PyCharm and WebStorm newest), with a pinned Verifier
  version and a `failureLevel` that includes `NOT_DYNAMIC`.
- A config that runs commands is gated on project trust.
- Scores follow Stryker's mutation score, so they can be lower than a tool's own "covered code" score for the
  same run.
- A workspace that set a capability-gated setting for an adapter without the capability reads Outdated once when
  the gate applies; there is no migration.
