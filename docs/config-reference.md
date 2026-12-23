# Configuration reference

Generated from `core/src/main/resources/schema/mutation-controller.schema.json` (published as
<https://rynasiewiczk.github.io/mutation-horde/schema/config/v1.json>) by `ConfigReferenceTest`; do not edit by hand. The schema is the contract:
an unknown key is an error, and `.mutation-controller.local.json` may set any key `.mutation-controller.json`
sets, overriding it (objects merge deep, arrays are replaced whole, `null` unsets a key, workspaces match by
`name`). Paths use `[]` for an array item and `*` for any key.

One layer of the controller configuration: .mutation-controller.json (committed, relative paths only) or .mutation-controller.local.json (gitignored, machine paths). Later layers override earlier ones; objects merge deep, arrays are replaced whole, null unsets a key, workspaces match by name.

| Key | Type | Description |
|---|---|---|
| `$schema` | string | Optional schema reference for editors. |
| `configVersion` | one of `1`, `2` | Version of this configuration format, independent of the plugin and the adapter protocol: 1, or 2 (which allows an inline marker description). |
| `protocolVersion` | one of `1`, `2` | Version of the adapter protocol the adapters in this file speak: 1, or 2 (which adds runFinished.partial). |
| `workspaces` | array of object (`workspace`) | Independently configured roots, each with its own adapter. Matched across layers by name. |
| `workspaces[].name` | string | Identifies the workspace across layers. |
| `workspaces[].root` | string | Workspace root, relative to the config file's directory in the committed file. |
| `workspaces[].sources` | object | Files that can be mutated. |
| `workspaces[].sources.include` | array of string (`globs`) | Globs of mutable source files, relative to the workspace root. |
| `workspaces[].sources.exclude` | array of string (`globs`) | Globs removed from include, e.g. generated code. |
| `workspaces[].tests` | object | Test files, used for related-test discovery when the adapter has no listTargets. |
| `workspaces[].tests.include` | array of string (`globs`) | Globs of test files, relative to the workspace root. |
| `workspaces[].tests.exclude` | array of string (`globs`) | Globs removed from include. |
| `workspaces[].tests.naming` | array of string or object | Naming patterns pairing a source with its tests; replaces the preset's patterns whole. Placeholders: {dir} (the path below the include glob's fixed prefix), {name}, {ext}. A pattern without a / matches the file name only. |
| `workspaces[].tests.naming[].source` | string | Pattern a source file must match. |
| `workspaces[].tests.naming[].test` | string | Pattern of the tests paired with it. |
| `workspaces[].tests.preset` | string | A shipped naming preset (dart, dart-flat, kotlin, java, js, ts, csharp) used when naming is not set. |
| `workspaces[].tests.learn` | boolean | Learn related tests from reports' coveredBy, killedBy and testFiles. |
| `workspaces[].tests.always` | array of string (`globs`) | Tests added to every target's related tests, for tests naming cannot see (integration, widget, architecture). |
| `workspaces[].tests.manifests` | array of string (`globs`) | Dependency manifests (e.g. the lockfile, analysis options) hashed with every run; a change marks the workspace's runs stale for tests. |
| `workspaces[].adapter` | object | How the controller drives the mutation tool. |
| `workspaces[].adapter.prepare` | array of string (`argv`) | Runs once before run. |
| `workspaces[].adapter.listTargets` | array of string (`argv`) | Prints the targets and their related tests. |
| `workspaces[].adapter.describe` | array of string (`argv`) | Optional. Prints, as JSON, what a run depends on (adapter id and version, tool and SDK version, effective mutators, and the input files whose change makes that stale); feeds the run fingerprint. |
| `workspaces[].adapter.listImports` | array of string (`argv`) | Optional. Prints, as a JSON object, each workspace file's imported workspace paths; feeds the opt-in DEPS_MAYBE check (staleness.transitiveDepth). |
| `workspaces[].adapter.run` | array of string (`argv`) | Runs the mutation tool. The only required command. |
| `workspaces[].adapter.cleanup` | array of string (`argv`) | Runs after run, also after a cancel, crash or timeout. Must never discard work it did not create. |
| `workspaces[].adapter.events` | one of `stdout`, `file` | Where run writes its newline-delimited JSON events: prefixed stdout lines, or ${eventsFile}. |
| `workspaces[].adapter.eventPrefix` | string | Prefix marking an event line on stdout when events is stdout. |
| `workspaces[].adapter.reportRoot` | string | Directory the final report's file paths are relative to, when it is not the workspace root. |
| `workspaces[].adapter.mutatesInPlace` | boolean | The tool rewrites source files; the controller snapshots and restores them and allows one run at a time. |
| `workspaces[].adapter.mutantRunMutatesInPlace` | boolean | A single-mutant run (Re-run this mutant, Confirm re-run) rewrites source files; the controller then snapshots, locks and restores them. Absent, it is true for an adapter declaring mutantTarget and otherwise takes the value of mutatesInPlace. |
| `workspaces[].adapter.exclusiveRun` | boolean | Allow one run of the workspace at a time although the tool edits no file, because runs share build output. Overrides concurrency.parallelRuns. |
| `workspaces[].adapter.minAdapterVersion` | string | The oldest adapter version, as describe reports it (adapter.version), this workspace needs. A run does not start when the adapter reports an older one or none. Compared segment by segment as numbers. |
| `workspaces[].adapter.ignoreMarkerDialect` | one of `mutation-ignore`, `pit`, `stryker`, `stryker-js` | The comment the Ignore... action writes and the adapter reads: a mutation-ignore marker with a diff filter (default), one with a PIT mutator id, Stryker.NET's disable-once comment, or StrykerJS's disable next-line comment. |
| `workspaces[].adapter.ignoreMarker` | object | The marker described in full (configVersion 2); wins over ignoreMarkerDialect. The filter is what goes between the prefix and the reason. |
| `workspaces[].adapter.ignoreMarker.commentPrefix` | string | The comment up to where the filter goes, e.g. // Stryker disable once. |
| `workspaces[].adapter.ignoreMarker.reasonSeparator` | string | Between the filter (or the prefix) and the reason, e.g. ' : '. |
| `workspaces[].adapter.ignoreMarker.filterSource` | one of `diff`, `mutatorId`, `adapter` | Where the filter comes from: the mutant's diff, the mutator id, or the adapter's ignoreMarkerFilter on each mutant. |
| `workspaces[].adapter.ignoreMarker.filterRequired` | boolean | A mutant without a usable filter gets no marker (default false: the marker is written without a filter). |
| `workspaces[].adapter.ignoreMarker.forbiddenChars` | string | Characters a filter may not contain; it must cover the separator's characters and line breaks. |
| `workspaces[].adapter.ignoreMarker.whitespace` | one of `inner`, `none` | none (default): no whitespace in a filter; inner: spaces inside are fine. |
| `workspaces[].adapter.capabilities` | array of one of `sample`, `nested`, `testSelection`, `liveEvents`, `fileTarget`, `mutantTarget`, `mutantTimeout`, `stableIds`, `audit`, `ignores`, `baselineRuns`, `parallelJobs`, `changedLines`, `mutatorSelection` | What the adapter supports; gates the UI. |
| `workspaces[].adapter.env` | object of string (`env`) | Environment variables for the adapter commands. Secrets only as ${env:NAME} references. |
| `workspaces[].adapter.windows` | object (`osOverride`) | Applied on top of the adapter on this OS only; each key given replaces the adapter's. |
| `workspaces[].adapter.windows.executable` | string | Replaces the first argv element of every command this override does not give in full and whose first element names the same tool (file name without directory or extension), e.g. dart.bat for dart on Windows. Variables are expanded. |
| `workspaces[].adapter.windows.prepare` | array of string (`argv`) | A command as an argv array, launched without a shell. Elements may use ${variables}; each element stays one argument. |
| `workspaces[].adapter.windows.listTargets` | array of string (`argv`) | A command as an argv array, launched without a shell. Elements may use ${variables}; each element stays one argument. |
| `workspaces[].adapter.windows.describe` | array of string (`argv`) | A command as an argv array, launched without a shell. Elements may use ${variables}; each element stays one argument. |
| `workspaces[].adapter.windows.listImports` | array of string (`argv`) | A command as an argv array, launched without a shell. Elements may use ${variables}; each element stays one argument. |
| `workspaces[].adapter.windows.run` | array of string (`argv`) | A command as an argv array, launched without a shell. Elements may use ${variables}; each element stays one argument. |
| `workspaces[].adapter.windows.cleanup` | array of string (`argv`) | A command as an argv array, launched without a shell. Elements may use ${variables}; each element stays one argument. |
| `workspaces[].adapter.windows.env` | object of string (`env`) | Environment variables for the adapter commands. Secrets only as ${env:NAME} references. |
| `workspaces[].adapter.unix` | object (`osOverride`) | Applied on top of the adapter on this OS only; each key given replaces the adapter's. |
| `workspaces[].adapter.unix.executable` | string | Replaces the first argv element of every command this override does not give in full and whose first element names the same tool (file name without directory or extension), e.g. dart.bat for dart on Windows. Variables are expanded. |
| `workspaces[].adapter.unix.prepare` | array of string (`argv`) | A command as an argv array, launched without a shell. Elements may use ${variables}; each element stays one argument. |
| `workspaces[].adapter.unix.listTargets` | array of string (`argv`) | A command as an argv array, launched without a shell. Elements may use ${variables}; each element stays one argument. |
| `workspaces[].adapter.unix.describe` | array of string (`argv`) | A command as an argv array, launched without a shell. Elements may use ${variables}; each element stays one argument. |
| `workspaces[].adapter.unix.listImports` | array of string (`argv`) | A command as an argv array, launched without a shell. Elements may use ${variables}; each element stays one argument. |
| `workspaces[].adapter.unix.run` | array of string (`argv`) | A command as an argv array, launched without a shell. Elements may use ${variables}; each element stays one argument. |
| `workspaces[].adapter.unix.cleanup` | array of string (`argv`) | A command as an argv array, launched without a shell. Elements may use ${variables}; each element stays one argument. |
| `workspaces[].adapter.unix.env` | object of string (`env`) | Environment variables for the adapter commands. Secrets only as ${env:NAME} references. |
| `workspaces[].results` | object |  |
| `workspaces[].results.statusMap` | object of one of `passed`, `failed`, `ignored` | Presentation only: how each final-report status shows in the test tree. Never changes the score. |
| `workspaces[].results.thresholds` | object | Stryker score thresholds, in percent; low must not exceed high. |
| `workspaces[].results.thresholds.high` | integer |  |
| `workspaces[].results.thresholds.low` | integer |  |
| `workspaces[].results.thresholds.break` | integer | A run scoring below this fails (non-zero exit). Absent means no gate. Normally not above low. |
| `workspaces[].results.thresholds.coveredScore` | boolean | false (default): the gated score has all mutants in its denominator. true: only mutants some test covers. |
| `workspaces[].storage` | object | Where run reports are kept and for how long. |
| `workspaces[].storage.reports` | string | Report directory, relative to the workspace root. |
| `workspaces[].storage.reportName` | string | Report file name: a plain name with the placeholder {runId} (a sortable UTC timestamp id) and optionally {workspace}. |
| `workspaces[].storage.keepRuns` | integer (`positiveInt`) | Number of runs kept. |
| `workspaces[].storage.keepDays` | integer (`positiveInt`) | Days a run is kept. |
| `workspaces[].defaults` | object | Run options a run configuration or the per-run dialog may change. |
| `workspaces[].defaults.sample` | integer (`positiveInt`) | Mutants sampled per target; passed as ${sample}. |
| `workspaces[].defaults.nested` | boolean | Include nested folders of a target. |
| `workspaces[].defaults.timeout` | integer (`positiveInt`) | Per-mutant timeout in seconds, passed as ${timeout}; enforced by the adapter. |
| `workspaces[].defaults.jobs` | integer (`positiveInt`) | Parallel jobs inside one run; passed as ${jobs}. |
| `workspaces[].timeouts` | object | Timeouts the controller enforces, in seconds. |
| `workspaces[].timeouts.listTargets` | integer (`positiveInt`) | Seconds listTargets may take before it is killed. |
| `workspaces[].timeouts.describe` | integer (`positiveInt`) | Seconds describe may take before it is killed. |
| `workspaces[].timeouts.listImports` | integer (`positiveInt`) | Seconds listImports may take before it is killed. |
| `workspaces[].timeouts.run` | integer (`positiveInt`) | Whole run; on expiry the process tree is killed and cleanup runs. |
| `workspaces[].concurrency` | object |  |
| `workspaces[].concurrency.parallelRuns` | integer (`positiveInt`) | Runs at once in this workspace; always one for an adapter that mutates in place. |
| `workspaces[].watch` | array of string (`globs`) | Globs whose changes mark a target's last result stale. |
| `workspaces[].staleness` | object |  |
| `workspaces[].staleness.transitiveDepth` | integer (`positiveInt`) | Opt-in: mark a target DEPS_MAYBE when a file up to this many imports away (from listImports) changed after its run. Absent means off. |
| `workspaces[].baselineRuns` | integer (`positiveInt`) | Unmutated test runs per shard before mutants are tested, to flag flaky tests; passed as MUTATION_BASELINE_RUNS. Honoured by an adapter that declares the baselineRuns capability; the others ignore it. Absent leaves the adapter default (dart_mutant 2, PIT and Stryker.NET 1 so detection is opt-in there, otherwise the adapter's own default). |
| `workspaces[].mutators` | object | Which mutators the adapter may use, for an adapter declaring mutatorSelection. |
| `workspaces[].mutators.include` | array of string (`globs`) | Globs over mutator names; absent means every mutator. |
| `workspaces[].mutators.exclude` | array of string (`globs`) | Globs over mutator names removed from include; exclude wins. |
| `workspaces[].prompts` | object of string | Copy-as-prompt templates by name. |
| `workspaces[].tree` | object |  |
| `workspaces[].tree.grouping` | one of `file`, `directory` | How mutants are grouped in the results tree. |
| `workspaces[].tree.defaultFilter` | one of `all`, `failed` | Which mutants the results tree shows first. |
| `workspaces[].output` | object |  |
| `workspaces[].output.noisePatterns` | array of string (`globs`) | Regular expressions of adapter output lines hidden from the output pane. |
