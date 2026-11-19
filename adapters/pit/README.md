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

With the `mutatorSelection` capability the controller sets `MUTATION_MUTATORS` (`{"include":[...],"exclude":[...]}`, case-insensitive globs over PIT mutator ids and groups such as `DEFAULTS`). The listener drops non-matching mutants from the plan, so they are never tested or reported; exclude wins, and an unknown name is a `warning` event. An include that names no known id or group selects nothing: zero mutants, with a warning. The selection only filters the mutators PIT already generates (the build's `mutators`, `DEFAULTS` when unset), so including an id outside them, such as `NON_VOID_METHOD_CALLS` or a `STRONGER` member under `DEFAULTS`, gives fewer or no mutants; the listener warns about it.
