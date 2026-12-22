# PIT adapter

## Incremental analysis

PIT has no tool-incremental mode in this tool. The `historyInputLocation` / `historyOutputLocation`
(Gradle) and `historyInputFile` / `historyOutputFile` (Maven) parameters are deliberately not passed:
open-source PIT 1.30.1 has no history implementation (it needs the commercial arcmutate plugin), so
the parameters would be silently ignored. See https://pitest.org/quickstart/incremental_analysis/.

Incremental runs rely on the controller's file-level reuse only (rules in
[ADR 0003](../../docs/adr/0003-mutation-file-level-reuse.md)): files it reuses are not re-tested,
and the rest are passed to PIT as `${target}`.

The descriptors (`core/src/main/resources/adapters/pit-gradle.json`, `pit-maven.json`) are strict
JSON with no comment syntax, so this note lives here rather than in them.

## Listener delivery (Gradle)

The listener jar ships prebuilt in the plugin (reproducible, see `listener/build.gradle.kts`) and is extracted to
`lib/pit-listener-<v>.jar`. Nothing is built or installed on the user's machine, and `~/.m2` is never touched. The
controller passes `-I <adapterDir>/listener.init.gradle` to `describe` and `pitest`; the script adds the jar to the
`pitest` configuration of any build that applies `info.solidsoft.pitest`, and registers `describe` unless the build
defines its own. The user's build keeps its visible `pitest { ... }` block and has no listener line; the `listener`
prerequisite checks for `CONTROLLER_EVENTS`. `targetClasses` must name the project's base package: `*` crashes PIT's
coverage step on Gradle.

Configuration cache: checked 2026-12-05 with Gradle 9.1.0 and gradle-pitest-plugin 1.19.0 (two consecutive
`--configuration-cache pitest` runs and a `describe` run, all exit 0, no problems reported), so the script is safe with it.
`PitGradleInitScriptTest` (`./gradlew adapterContractTest`) runs the route against an empty `GRADLE_USER_HOME`.

## Listener delivery (Maven)

The pom keeps the listener coordinates (it names them under `pitest-maven` and `exec-maven-plugin`
`<dependencies>`). The controller adds `-Dmaven.repo.local.tail=<adapterDir>/m2` to `describe` and to the run: a
read-only repository chained behind the user's local repository, holding only the bundled listener version. Maven copies
nothing from it into the user's repository, so `~/.m2` stays untouched, and there is no `prepare` step. It needs Maven
3.9.0 or newer (the property does not exist before), which the `mavenWrapper` prerequisite reads from
`.mvn/wrapper/maven-wrapper.properties`. The tail holds only the bundled listener version, so a pom naming an older version is Too old with the updated
snippet and a newer one warns; every listener version in the pom counts, not the first. (An older listener still
in the user's own `~/.m2` from the former `publishToMavenLocal` would resolve from there, which is why the check
flags it.) The `file://` plugin repository route is not used: it
warns about missing checksums and caches the listener in the user's repository, so a rebuilt jar of the same version is
not picked up. `PitAdapterContractTest` runs this route on a project in a folder with spaces, against an empty local
repository, and asserts that no listener file reaches it.

## Reusing results

`--reuse` needs the adapter's `listImports` command: `java -cp pit-listener-<v>.jar ...pit.ListImports --workspace DIR`
prints the import graph of every `.java` and `.kt` file outside build output, from the sources alone (nothing is
compiled and PIT does not run). Edges are at **package level**, so an edit to one file re-tests the whole package and
every file that imports it:

- a file depends on every file of its own package (the `package` declaration, not the folder) and of each package it
  imports, names with a wildcard or a static import, or writes in full in code;
- a package matches on the longest known-package prefix, on segment boundaries; the JDK and libraries give no edge;
- a source it cannot read (not UTF-8, an unterminated comment, a `package` keyword it cannot parse as a declaration)
  depends on every file and every file on it, and is named on stderr;
- `.java` and `.kt` files under `src/<set>/resources` are test data, not sources, and are not scanned.

The output is linear in the number of files: a package's files form a ring (each has one edge to the next, the last to
the first), and a file has one edge to the first file of each package it depends on. Every file reaches exactly what
the package-level rules above give. `staleness.transitiveDepth` counts hops along those edges, so a depth below the
size of a package can leave some of its files out of the Outdated badge; reuse always follows the whole closure.

Limits: annotation-processor output is not scanned (generated sources are not in the tree). Only sources inside the
workspace are scanned: in a multi-module build whose workspace is one module, the parent's and sibling modules'
sources are not seen, so an edit there leaves this module's results reused; root the workspace at the build root to
cover them. Maven `SNAPSHOT` and version-range drift is not hashed, because Maven has no lock file; Gradle lock files
are. The build and dependency files the descriptors hash (`tests.manifests`) are every `pom.xml` and
`.mvn/wrapper/maven-wrapper.properties` for `pit-maven`, and every `build.gradle[.kts]` and `settings.gradle[.kts]`,
`gradle.properties`, `gradle/libs.versions.toml`, the wrapper properties and `*.lockfile` for `pit-gradle`.

## Diff mode

A diff run gives the listener `MUTATION_CHANGED_LINES`, a JSON file of workspace-relative path to
1-based line ranges. The listener (`ControllerRun.keeps`, PIT's main process) drops every mutant whose
report line is outside those ranges, before any mutant is tested.

- **Line used:** the same as the report: PIT's `MutationDetails` line, and when it is past the end of
  the source file, mapped through the class's `KotlinDebug` SMAP to the call site (`Smap.callSite`).
  A mutant in code inlined into a changed line is kept; one inlined into an unchanged line is dropped.
- **Unmappable lines:** a line past the end of the file with no SMAP range covering it (no `KotlinDebug`
  stratum, or a gap) is dropped, because the report would show the raw line that the controller then cuts. One stderr line counts them.
- **Gradle:** the pitest task is a `JavaExec`, so the variable reaches PIT's JVM by inheritance. Check it
  with `MUTATION_CHANGED_LINES=x ./gradlew checkChangedLinesPassthrough` in `presets/gradle`. This is a manual
  check: no test, script or CI step runs it, and it reads the task graph at execution time, so it is not
  configuration-cache safe (run it with `--no-configuration-cache`). Minions
  never see it and do not need it.
- **Limits:** the filter is per mutant line, so a mutant on an unchanged line whose behaviour changed
  because of an edit elsewhere (a changed callee, constant or type) is not tested. Whole-line
  granularity: PIT reports no columns. A file the map does not name has no changed lines. Java
  `static final` constant inlining across files is not tracked.
- **Verified on the Gradle preset** (2026-11-20): a diff run on `core/.../ChangedLines.kt` with only line 35
  changed kept exactly the 10 mutants the full run reports on line 35 — 6 at PIT line 35 and 4 inlined from
  the stdlib `any` (PIT lines 127/128, past the end of the 117-line file, mapped through the SMAP) — and
  dropped the other 61, including mutants inlined into unchanged lines. The preset compiles `core/`'s sources
  and tests alongside `ui/`'s; run `./gradlew :core:bundleAdapters` from the repository root first. Some `ui/`/`core/`
  tests (wizard, config overview) do not pass inside PIT minions, so a full-suite `pitest` run fails its
  green-suite check; narrow `targetTests` for a manual run.

## Ignores and Audit run

With the `ignores` capability the listener reads `${workspaceRoot}/mutation-ignore.json` and `// mutation-ignore next-line [<mutator>, ...] : <reason>` markers in Java and Kotlin sources. Both are applied in the plan interceptor, in PIT's main process; an ignored mutant is not tested, and is reported as `Ignored` with `<reason> (ignored by <source>)` (`mutation-ignore.json#<index>` or `<path>:<line>`), each with a `mutantTested` event, and it stays in `planReady` and the report. A malformed file applies no rule, warns once and makes the run partial.

- **Rules.** `path` is a glob over the workspace-relative source file. `call` is `<method>` or `<target glob>.<method>` and matches the INVOKE: the target matches the owner's qualified, simple or innermost name, or any type it extends or implements that the class path can load; a bare method matches any owner; every overload matches. A `call` rule covers the INVOKE and the instructions that compute its receiver and arguments (a backward slice over the method's bytecode, transitively, with the conditional jumps that choose between operands, as in `log(x > 0 ? a : b)`), not the rest of the line: in `if (x > 0) audit.log(a);` the `x > 0` mutants are kept. An operand computed in an earlier statement and passed through a local variable is not followed. A lambda body is its own method, so a rule matches inside it only. `mutators` names PIT ids or groups (`MATH`, `REMOVE_CONDITIONALS`).
- **Markers.** A marker matches the source line below it, after the SMAP mapping: an inlined Kotlin line matches at its call site, not at the inline function's definition. Other lines of a multi-line statement are not matched. Only a line that is nothing but a `//` comment outside any string, text block, raw string or block comment is a marker. A class whose source file cannot be found (a package that differs from its directory) warns once and its markers are not read.
- **Stale ignores.** After the run, a rule or marker that matched no mutant in the covered files (every source file in the target, judged before changed lines, mutator selection and re-run filters narrow the mutants) is a `warning`. A `call` rule is judged only on a run without a target; a single-mutant re-run warns about nothing.
- **Mutators the selection excludes.** The main process generates the union of the active mutators and those named by rules and markers, so a rule naming an excluded or non-default mutator is judged on real mutants; the extras are dropped before testing and are not reported. A minion builds the plain selection. PIT builds the engine before the plan interceptor, so the choice waits for the first mutator request.
- **`describe`.** It declares `mutation-ignore.json` in `inputGlobs` and fingerprints it as `describe.ignoreFile`, so editing the file marks earlier results Outdated.
- **Audit run.** With `audit`, `MUTATION_AUDIT=1` tests the mutants an ignore covers: they keep their status and only the reason changes, to `ignore <source> no longer needed` (Killed), `ignore <source> (timed out) no longer needed` (Timeout) or `ignore <source> still needed` (Survived, NoCoverage); CompileError and RuntimeError get no label. Nothing is reported `Ignored` in an audit run.

The validation fixture covers the rule, marker, `call` rule and stale ignore scenarios; the Audit run is covered by the listener's unit tests only, because the CLI cannot start one.

## Re-run this mutant

With the `mutantTarget` capability, `MUTATION_RERUN` names a JSON file `{"id", "original", "flaky": []}`. The listener keeps only the mutant with that id: it is planned, tested and reported with its real status (an ignore rule that still matches reports `Ignored`). The line the mutant is reported on (SMAP-mapped, CR removed) must still equal `original`; if it changed, no result is produced and a `warning` names the line. An edit above the method only shifts the line and does not matter, because the id has no line in it. An edit inside the same method, above the mutant, shifts the instruction indexes in the id, so the id can name another instruction; when that instruction is on a textually identical line (`i++;`, `return null;`) the guard cannot tell, and the re-run reports that other mutant under the old id. A ratchet's Confirm re-run is not affected, because its source is unchanged. An id that is not found produces no `mutantTested` event. A missing or malformed file is an adapter error, never a whole-file run; `flaky` is ignored, since PIT reuses no results.

The coverage stage is not narrowed (no `targetTests`): a PIT mutant re-run pays the build's full coverage stage before the one mutant is tested. `${tests}` only filters which tests run against that mutant, so a mutant whose covering test is not in it can read NoCoverage where the first run read Survived; a Confirm re-run treats that as unable to confirm, and the regression stands. The ratchet re-runs at most 25 newly survived mutants (one build each); the rest stay regressions with a warning.

## Mutator selection

With the `mutatorSelection` capability the controller sets `MUTATION_MUTATORS` (`{"include":[...],"exclude":[...]}`, case-insensitive globs over PIT mutator ids and groups such as `DEFAULTS`). The controller engine (`mutationEngine = "controller"` in Gradle, `<mutationEngine>controller</mutationEngine>` in Maven) applies it when PIT builds its mutators, so an excluded mutant is never generated and no listener drop is involved. An include replaces the build's `mutators` (`DEFAULTS` when unset), so it can name ids the build does not list, such as `NON_VOID_METHOD_CALLS`; an exclude is appended as `-ID`, and exclude wins. An unknown name is a `warning` event. An include that names no known id or group leaves an empty mutator list, so the presets and snippets set `failWhenNoMutations = false` (`<failWhenNoMutations>false</failWhenNoMutations>`); otherwise pitest fails with no mutations. `describe` reports the build's own `mutators`, before any selection.

A build without the controller engine ignores the selection and tests and reports every mutant, so the wizard checks for it (the `controllerEngine` prerequisite) and shows the snippet when it is missing.

## Unmutated test runs

With the `baselineRuns` capability the controller sets `MUTATION_BASELINE_RUNS` (N). The descriptor's `run` is `java -cp <pit-listener jar> pl.rynasiewicz.mutationtesting.pit.Launcher <options> -- <the build's PIT command>`; The plugin ships that jar prebuilt in the adapter bundle. No build file change is needed: the launcher runs the build's own test task, so the wizard has no new prerequisite or hint beyond the existing `java` one (the descriptor runs `java` from `PATH`; the launcher is compiled for Java 11).

- **Absent or 1:** PIT starts directly. Its own check still catches a red suite: the launcher scans PIT's output for `did not pass without mutation`, and when PIT exits non-zero with an empty events file it ends the run as `runFinished.partial` instead of an adapter error.
- **N >= 2:** the test task runs N times first (Maven `mvnw -q test [-Dtest=<classes>]`, Gradle `gradlew -q cleanTest test --continue [--tests <class>...]`). `${tests}` (`;`-separated, as the controller joins it; `,` is accepted too) maps `src/test/java` and `src/test/kotlin` files to class names; Gradle also gets `--no-build-cache`, so a cached `test` result cannot hide a flip; the report directory (`target/surefire-reports`, `build/test-results/test`) is cleared before each run, and an empty directory after a green run is a setup error, and so is a build that reports it ran no test (`No tests were executed`, `No tests found for given includes`), which is an error and not a Partial run. A test whose outcome differs between runs is flaky; the names go to the listener in a hand-off file (`MUTATION_BASELINE_HANDOFF`), which emits one `flakyTests` event and the warnings after it truncates the events file. A red or all-crashed baseline ends the run as partial with a reason and an empty report; PIT is not started. A non-zero exit with no failing test named is a crash, dropped from the comparison.
- Comparing the runs is the pure step every adapter shares: it must pass all cases in `adapters/contract/unmutated-run-cases.json`.
- The test runs get `MUTATION_UNMUTATED_RUN=1` in their environment (PIT and its minions do not), so a test can alternate only there; the `validation/jvm` fixture does. Surefire `<flakyFailure>`/`<flakyError>` and a test reported twice with different results in one run count as flaky; a failing invocation of a parameterized test stays failed.
- If PIT's own check fails after green Unmutated test runs (a flaky test failed its coverage run), the run is Partial and still sends `flakyTests`; this is the one case where a Flaky test makes a run partial, because PIT cannot continue. A red baseline reports its failing tests but not the flaky ones.
- **`MUTATION_RERUN` set:** no Unmutated test runs. **0 or non-numeric:** a warning, treated as 1.
- Mutant statuses are never changed by flakiness (PIT has no Flaky-only kill reason, see the spike below). Cost: N extra suite runs (about 12 s each on `validation/jvm`).
- Known gaps: ids are written for JUnit 5. A parameterized or dynamic test whose XML name has no method name, a method with parameters (`m(TestInfo)`), a `@DisplayName`, and JUnit 4, vintage or TestNG tests map to an id that matches no PIT killer; they are still counted as flaky by name. The test command is `mvnw test` / `gradlew test` with only the selection: profile, `-pl` or `-P` flags in the PIT argv are not copied, and the reports are read from the root module's `target/surefire-reports` / `build/test-results/test` (single-module builds). The test runs have no timeout of their own. The Gradle path was checked on a scratch project (two classes, one flaky, `;` selection); the `presets/gradle` project itself did not compile on 2026-11-29 because of uncommitted edits in `ui/` and `core/` by another session.

## `testFiles`: which source a test id belongs to

The report's `testFiles` ties each killing or covering test id to its test source. The class named by the id gives the file name (its `SourceFile`) and package; the workspace is walked by name only (never `src/main`) and a candidate's package is read only when a class needs it. When several files fit (the same class name in two modules), the test class's own location on PIT's class path decides: the file of the deepest module (the path before its `src` segment) that contains it. A location that is unknown or outside the workspace is accepted only when exactly one file fits; otherwise the id is left out of `testFiles` and the report says `testFilesIncomplete`. The listing is built once, when the first test is discovered, so it reflects the workspace at that moment. Known limit: a build that writes every module's test classes outside the module directory (for example a shared root `build/<module>`) gives no module that contains the location, so a class found in more than one module is left out.

## Unmutated test runs: spike (2026-11-29)

Measured on `validation/jvm` (Shop, 15 tests, 21 mutants; Windows 11, JDK 21, Maven 3.9.11, offline).

- **Cost.** `mvnw test` takes 12 s; one PIT run (`test-compile pitest:mutationCoverage`) takes 19-23 s. N = 2 therefore adds about 24 s,
  roughly doubling the run on a suite this small; the cost is N full suite runs before PIT's own coverage run. Gradle was not timed (no Gradle fixture); it pays the same N runs.
- **What a red suite does today.** PIT's own check fails the build: exit 1, `1 tests did not pass without mutation when calculating line coverage.
  Mutation testing requires a green suite.`, and the events file is left empty (`CONTROLLER_EVENTS` never gets `planReady` or `runFinished`).
  The controller therefore sees an adapter error, not a Partial run. PIT runs the suite once, so a flaky test that passes that once is not seen at all.
- **Stale reports.** `mvnw test -Dtest=NoSuchTest` exits 1 and leaves the previous `target/surefire-reports/*.xml` in place, so a reader must clear the report directory before each run
  (Maven: the surefire directory; Gradle: `cleanTest`, since the `test` task is up to date otherwise).
- **Mechanisms.**
  - (a) build template: N is not known when the build is configured (Maven cannot loop an execution, Gradle needs N static `Test` tasks), every user's build must carry them, and stale XML is the build's problem. Rejected.
  - (c) JUnit Platform listener: it is loaded in PIT's coverage stage and in every minion as well, so it cannot tell an Unmutated run from the rest, it still needs the suite run N times, and it needs a user dependency on the test classpath. Rejected.
  - (b) launcher: **chosen.** One run argv; N is read from `MUTATION_BASELINE_RUNS` at run time; the build needs nothing beyond the listener it already has (the launcher is a JDK-only main class in pit-listener, so the descriptor
    runs it with `java -cp <pit-listener jar>`); it clears the report directory, runs the test task N times, reads the JUnit XML, and either writes `runFinished` with `partial` (red baseline, PIT not started) or starts PIT with the flaky names for the listener to emit as `flakyTests`.
    The listener truncates the events file when PIT starts, so the launcher must hand names over (system property or file), not append them first.
  - It needs the JUnit XML parser and id normalisation (next task). Surefire names are `classname` + `name`; Gradle XML uses the same attributes. Exit code 1 with no `<failure>`/`<error>` in the XML is a crash, as on Stryker.NET.
- **Argv (to be wired).** Maven: `mvnw -q test [-Dtest=<classes from ${tests}>]`, XML in `target/surefire-reports`. Gradle: `gradlew -q cleanTest test --continue [--tests <class>...]`, XML in `build/test-results/test`. Test selection maps `${tests}` files (workspace-relative paths) to class names; a selection that matches no class makes Maven exit 1 with stale XML, so an empty XML set after clearing is a setup error. Not run on Gradle in this spike.
- **`fullMutationMatrix`.** Technically works, no-go for Flaky-only kill. With `-DfullMutationMatrix=true` the listener's `MutationResult.getKillingTests()` returns every killer (a scratch copy with a duplicate test: 3 mutants with 2 killers, 0 without the flag), and the run time was unchanged on this fixture.
  But (1) PIT 1.30.1 refuses it unless the XML output format is also configured (`Full mutation matrix is only supported in the output format XML`), so every build gains a format it does not use; (2) its cost grows with tests x mutants and was not measured on a large suite; (3) the tracker lists correctness bugs that
  this fixture did not exercise: #1046 (parameterized test init failure gives a wrong matrix), #630 (TIMED_OUT in the matrix), #535 (methods missing from the matrix). So the adapter does not set `fullMutationMatrix` and does not set the Flaky-only kill reason on PIT; a Killed mutant keeps its status and reason.
- **pitest tracker** (hcoles/pitest, searched 2026-11-29 for "flaky", "baseline", "full mutation matrix"): #969 JUnit test flaky when run in PIT (closed), #193 investigate flakey build (closed), #1430 slower after upgrade (closed, unrelated),
  #630, #1046, #535 (open, matrix), #510 and #610 (closed, matrix feature and an empty `getSucceedingTests`). No issue asks for a baseline flakiness check or a flaky-test report.
