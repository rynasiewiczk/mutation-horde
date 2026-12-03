# Mutation Explorer: ideas

A backlog of ideas for the mutation testing controller / Mutation Explorer that are not in any
track's plan yet. When an idea becomes work, move it into a track's `spec.md` and delete it here.

Entry format: `- **Name** (source, date): what and why.`

## Deferred past v1

- **More adapters** (controller spec, Out of scope): StrykerJS (spiked; reporter plugin or the
  MSP bridge), then mutmut.
- **"Own files only" folder runs** (controller spec, Out of scope): the controller expands a folder
  to its direct files and passes them as the comma-separated `${target}` (needs `fileTarget`).
  Stored as a subset run, so it never becomes the folder's last score or clears stale dots. Then
  remove the `nested` capability from the protocol.
- **Sampling with dart_mutant** (controller spec, Out of scope): blocked because `--sample` has no
  seed, and a sampled run never clears stale dots or removes learned links.
- **Per-run dialog configuration layer** (controller spec, Configuration).
- **MSP as a second transport** (controller spec, StrykerJS spike): a built-in bridge that turns
  MSP notifications into contract events and synthesises the report.
- **VS Code front-end** (controller spec, Out of scope): the contract keeps it possible.
- **Adapters as ecosystem packages** (wizard spec, decision 3, 2026-11-07): publish dart_mutant as
  a pub package and PIT as a Maven/Gradle artifact. The wizard then adds a dependency instead of
  extracting bundled files. This is the target state recorded in ADR 0027.
- **Extension point for third-party adapter descriptors** (wizard spec, decision 7, 2026-11-07): an
  IntelliJ extension point so other plugins can contribute descriptors. Deferred past v1.
- **Report vs live-event mutant count check** (release wayfinder, "Adapter distribution", 2026-11-23): fail a
  run whose final report's mutant count differs from the live `mutantTested` events, so listener/PIT version
  skew that silently drops events cannot inflate a score.

## Finer reuse on multi-file runs (from the reuse tests track, 2026-11-29)

- **Per-test closure digests.** Reuse seeds every closure with every test the run uses, so on a run of several files an edit to any of them tests every file again. A closure digest per used test would let a file ignore tests that never reach it. Only worth it if measurement shows the coarse rule is costly.
- **`coveredBy`-based attribution.** Attribute tests to files by the mutants' `coveredBy` instead of seeding all of them. Same condition.

## Follow-ups from the reuse parity track (2026-12-03)

- **Leaf-edit gain is 0% on PIT and Stryker.NET** (measurement, `validation/measurement/RESULTS.md`, 501 and 650 mutants): below the 20% line, so the go/no-go follow-up is open. The cause is the seeding rule (every test seeds every closure, ADR 0030 amendment 2026-11-29) on an unrestricted run, not the graph granularity; the measurement does not test the granularity. Order: per-test closure digests first (see "Finer reuse on multi-file runs"); a namespace-level or class-level graph gains nothing before them. Then extend `measure.py` with a restricted-run scenario (one package or project as the target, an edit in another one) and a Stryker.NET workspace of several source projects, and re-measure (target: leaf-edit gain of at least 20%).
- **A file reported with zero mutants is always tested again** (measurement review): `Reuse.kt` returns `NO_PRIOR` for an empty previous result, so one mutant-free file (an interface, a record, `Base() => 3` on Stryker.NET) starts the adapter on every run and caps the gain of an unchanged rerun. Recording "zero mutants, source and closure unchanged" as reusable would remove it.
- **Closure CPU and memory grow with N squared** (track review): each file's closure copies every member its seeds reach and is hashed again, so when the seeds reach everything (the normal case) 5,000 files hold about 25M set entries and hash about 2 GB per non-diff run. Compute the seed part of the digest once, keep only each file's extra members, bump `Closures.VERSION`, and add an allocation or timing budget to `ImportGraphCostTest`.
- **`transitiveDepth` tooltip** (track review): "How many import levels are followed" (`ConfigLabels.kt`) is misleading on PIT and Stryker.NET, where depth counts ring hops. Needs a per-adapter wording (consult `jetbrains-ux-expert`), and a `mutation-expert` view on whether depth should follow a whole ring as one step.
- **Namespace-level C# graph** (reuse parity spec, Out of scope): the dependency-free middle step between project level and Roslyn.
- **Flaky-only kill reuse** (reuse parity spec, Out of scope): `Reuse.kt` ignores `flakyTests`, so a kill by a test that flipped in the baseline is not carried across hops.
- **`cross-file-outdated` cannot tell an import edge from a package or seed edge** (Phase 1 review, finding 4): a fixture where the edited file is reached only through an import would pin the edge kind.
- **Stryker.NET folder targets are a bug, not an idea** (found by the measurement, 2026-12-03; known limit in `adapters/stryker_net/README.md`; needs a bug track): `Run.MutateGlob` turns a folder target into one `--mutate` glob equal to the folder, which matches no file (all mutants read "Removed by mutate filter"), and `Resolution.Resolve` rejects a target equal to the project folder ("is not in a C# source project"). The measurement names every source file. Fix: expand a folder to `folder/**/*.cs`, and accept the project folder.
- **Extra manifests** (reuse parity spec, Out of scope): `src/*/resources/**`, `.mvn/*.config`, `buildSrc/src/**`, `lombok.config`, other `*.props`/`*.targets`, `.editorconfig`, `*.globalconfig`, `*.runsettings`, `NuGet.config`.

## Considered and rejected

- **MSP as *the* contract** (controller spec, StrykerJS spike): MSP returns no final report, so
  history, `testFiles` and learned discovery would depend on a reassembled report.
- **Per-mutant incremental reuse, Stryker-incremental style** (staleness spec, Out of scope). Stays rejected; file-level reuse is the accepted form, see [ADR 0030](../../../../docs/adr/0030-mutation-file-level-reuse.md).
- **AST/format-normalised hashing** (staleness spec, Out of scope).
- **Debugging mutants** (controller spec, Out of scope).

## Inbox

<!-- New ideas go here. -->

- **Seeded sampling with a confidence interval** (mutation-expert gap review 3.5, 2026-11-15):
  show a sampled score as score ± a Wilson interval so a small sample isn't read as precise.
  Extends "Sampling with dart_mutant" above.
- **Score trend view** (gap review 3.6, 2026-11-15): per-target score over time from stored
  history entries, marking runs whose fingerprint changed.
- **Infection and cargo-mutants adapters** (gap review 3.7, 2026-11-15): candidates after
  StrykerJS and mutmut; cargo-mutants has no schema report and needs conversion.

- **Flaky-kill re-run during a normal run** (review follow-ups m7, 2026-11-21): re-run a Killed mutant whose only failing tests are flaky and report it as a RuntimeError instead of Killed. The robustness track chose flag-only (2026-11-19); the status stays Killed with the reason "killed only by flaky test(s)". Needs the failing-test ids in `killedBy` and costs one extra mutant run per flaky kill.
- **Align IDE and CLI learned discovery** (review follow-ups m5, 2026-11-21): the CLI turns learned test discovery off while the IDE uses it, so the same target can select different tests in the two. Decide one behaviour, or make the difference visible in the run summary.
- **Dart per-test coverage for `coveredBy`** (review follow-ups, 2026-11-21): Dart has no per-test coverage, so the adapter omits `coveredBy` rather than list tests that may not cover the mutant. Per-test lcov (one coverage run per test file) would let the per-test view show covering tests on Dart.

- **Gate a test-only PR on a narrower set than the mapped sources' survivors** (review follow-ups J1, 2026-11-21): a test-only diff run mutates every source the changed tests reach, transitively, so it can fail on survivors that predate the PR. Alternatives: map direct imports only; fail only on a regression against the last full run; select mutants by `killedBy` (those the changed tests kill or could kill).

Tracked work from the same review is ordered in [ROADMAP.md](ROADMAP.md).

## PIT findings from the JVM validation fixture (2026-11-22)
- PIT stops at the engine stage when a mutator include matches nothing ("No mutations found"): the listener is never built, so no
  `warning` event and no finish event; the run ends exit 4 "adapter exited without finishing the run". Dart gives exit 3 plus a warning.
  Golden: `validation/jvm/expected/pit-maven/unknown-mutator-glob.json` pins the current behaviour.
- The listener writes no `testFiles` and `killedBy` holds raw pitest-junit5 ids, so the Per-test view has no rows for PIT.
- A directory target (`src/main/java/shop`) selects no related tests on PIT ("No related tests ... nothing to run"), unlike Dart's `lib`;
  check whether discovery without `listTargets` should collect tests below a folder.
- PIT's default `fullMutationMatrix=false` records only the first killing test per mutant.

## Stryker.NET findings from the .NET validation fixture (2026-11-23)
- The adapter's `unknown mutator` warning (`MutatorSelection.cs`) reaches the CLI on stdout as `stryker-net adapter: warning: ...`, not as a
  stderr `warning: ` line as on Dart. `validation/dotnet/expected/stryker-net/unknown-mutator-glob.json` asserts `stdoutContains` for now;
  switch it to `warnings` once the adapter routes it through the warning channel.
- `// Stryker disable once all` ignores every mutant of the line, not only the equivalent one; the fixture uses `Equality`, which still
  hides the killable `<` mutant. A narrower per-mutator comment is not available.
- Only the TFM (net8.0) is pinned: a `global.json` for SDK 8 breaks hosts that have only a newer SDK. The CompileError result was recorded
  on SDK 10.0.102 building net8.0.
- Nothing asserts that no testhost/MSBuild/VBCSCompiler process survives a timed-out or cancelled Stryker.NET run (Phase 6 IDE checklist).
- The per-test-view catalogue intent ("different mutants killed by different tests") is unproven on PIT and .NET, which target Discount only.

## Automated dynamic-unload smoke (from "CI release gates", 2026-11-23)
- Replace the manual install → run → unload → reinstall release-checklist step with a Starter/Driver job (`testIdeUi`, `xvfb-run`) on IU newest: `ide.plugins.snapshot.on.unload.fail=true`, DEBUG on `#com.intellij.ide.plugins.DynamicPlugins`, assert no "unload failed". Weekly and non-gating first; gate once stable.

## Headless Audit run (from the validation track, 2026-11-28)
- `mutation-controller run` has no flag for an Audit run (`HeadlessRun.kt` parses `--break`, `--since`, `--reuse`, `--ratchet` and their companions, nothing for Audit), so the validation fixtures cannot script Audit Ignores; it is walked by hand in `validation/IDE-CHECKLIST.md`. A headless flag would let a scenario assert that an Audit run reports `Killed` or `Timeout` mutants as no longer needed.
