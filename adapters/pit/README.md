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

## Mutator selection

With the `mutatorSelection` capability the controller sets `MUTATION_MUTATORS` (`{"include":[...],"exclude":[...]}`, case-insensitive globs over PIT mutator ids and groups such as `DEFAULTS`). The controller engine (`mutationEngine = "controller"` in Gradle, `<mutationEngine>controller</mutationEngine>` in Maven) applies it when PIT builds its mutators, so an excluded mutant is never generated and no listener drop is involved. An include replaces the build's `mutators` (`DEFAULTS` when unset), so it can name ids the build does not list, such as `NON_VOID_METHOD_CALLS`; an exclude is appended as `-ID`, and exclude wins. An unknown name is a `warning` event. An include that names no known id or group leaves an empty mutator list, so the presets and snippets set `failWhenNoMutations = false` (`<failWhenNoMutations>false</failWhenNoMutations>`); otherwise pitest fails with no mutations. `describe` reports the build's own `mutators`, before any selection.

A build without the controller engine ignores the selection and tests and reports every mutant, so the wizard checks for it (the `controllerEngine` prerequisite) and shows the snippet when it is missing.
