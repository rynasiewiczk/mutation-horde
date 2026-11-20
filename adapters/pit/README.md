# PIT adapter

## Incremental analysis

PIT has no tool-incremental mode in this tool. The `historyInputLocation` / `historyOutputLocation`
(Gradle) and `historyInputFile` / `historyOutputFile` (Maven) parameters are deliberately not passed:
open-source PIT 1.30.1 has no history implementation (it needs the commercial arcmutate plugin), so
the parameters would be silently ignored. See https://pitest.org/quickstart/incremental_analysis/.

Incremental runs rely on the controller's file-level reuse only (rules in
[ADR 0030](../../../../../../docs/adr/0030-mutation-file-level-reuse.md)): files it reuses are not re-tested,
and the rest are passed to PIT as `${target}`.

The descriptors (`core/src/main/resources/adapters/pit-gradle.json`, `pit-maven.json`) are strict
JSON with no comment syntax, so this note lives here rather than in them.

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
  and tests alongside `ui/`'s; run `:core:bundleAdapters` from `tool/mutation` first. Some `ui/`/`core/`
  tests (wizard, config overview) do not pass inside PIT minions, so a full-suite `pitest` run fails its
  green-suite check; narrow `targetTests` for a manual run.

## Mutator selection

With the `mutatorSelection` capability the controller sets `MUTATION_MUTATORS` (`{"include":[...],"exclude":[...]}`, case-insensitive globs over PIT mutator ids and groups such as `DEFAULTS`). The controller engine (`mutationEngine = "controller"` in Gradle, `<mutationEngine>controller</mutationEngine>` in Maven) applies it when PIT builds its mutators, so an excluded mutant is never generated and no listener drop is involved. An include replaces the build's `mutators` (`DEFAULTS` when unset), so it can name ids the build does not list, such as `NON_VOID_METHOD_CALLS`; an exclude is appended as `-ID`, and exclude wins. An unknown name is a `warning` event. An include that names no known id or group leaves an empty mutator list, so the presets and snippets set `failWhenNoMutations = false` (`<failWhenNoMutations>false</failWhenNoMutations>`); otherwise pitest fails with no mutations. `describe` reports the build's own `mutators`, before any selection.

A build without the controller engine ignores the selection and tests and reports every mutant, so the wizard checks for it (the `controllerEngine` prerequisite) and shows the snippet when it is missing.
