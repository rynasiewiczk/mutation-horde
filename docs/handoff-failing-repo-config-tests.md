# Handoff: 7 failing tests that read this repo's own mutation config

Written 2026-12-05 for a fresh agent. Paths are relative to `mobile/app/tool/mutation/` unless they start with `mobile/`.

## State

`./gradlew test` (run in `mobile/app/tool/mutation`) is red with exactly 7 failures. They fail the same on a clean HEAD, so they are not from the
`mobile_mutationonboardingpolicy_20261205` track (checked by stashing its changes).

| Test | Module | Failure |
|---|---|---|
| `RepoConfigTest` x5 | `core` | 4x `IllegalArgumentException: List has more than one element` (a `workspaces!!.single()` at `RepoConfigTest.kt:67` and `:157`); 1x `Layout: /workspaces/0/tests/naming missing ==> expected: <false> but was: <true>` (`every hard-coded area of the spec has a config value or a reason`) |
| `WizardEquivalenceTest` `the wizard reproduces this repo's config()` | `ui` | diff list starts `/workspaces/0/adapter/capabilities/10: expected "mutatorSelection", got (absent)`, `.../3: expected "mutantTarget", got "mutantTimeout"`, ... |

(`RepoConfigTest` shows 5 failing cases in the XML; the run summary counted 6 for `core`, so re-run to get the exact list before fixing.)

## Likely cause (not yet confirmed by a fix)

Commit `a2ba09f9` ("feat(mutation): add dart_mutant adapter and update controller workspace config") rewrote `mobile/app/.mutation-controller.json`
(+373 lines). It now has three workspaces: `app` (line ~19), `dotnet` (~135), `jvm` (~240). The tests were written for a one-workspace
config (`.single()`), and `WizardEquivalenceTest` compares the wizard's generated config for the dart_mutant descriptor with workspace 0 of that
file, whose `capabilities` list order and content now differ from the descriptor's.

## What to do

1. Run `./gradlew :core:test --tests '*RepoConfigTest'` and `cd ui && ../gradlew :ui:test --tests '*WizardEquivalenceTest'` to see the current failures.
2. Decide per test which side is wrong:
   - `RepoConfigTest`: select the `app` workspace by name instead of `.single()`; check the `tests/naming` area (a hard-coded area the spec expects to have a config value or a stated reason) against the new config.
   - `WizardEquivalenceTest`: compare the dart_mutant descriptor's output with the `app` workspace, and decide whether the descriptor
     (`core/src/main/resources/adapters/dart_mutant.json`) or the committed config is out of date (capability order and the missing `mutatorSelection`).
3. Do not weaken a test to pass. If the committed config is the stale side, fix the config; if the test's single-workspace assumption is stale, fix the test.
4. Finish with a full `./gradlew test` (core and ui) green, plus `cd ui && ../gradlew :ui:test`.

## Context to read first

- `CONTEXT.md` (mutation glossary) and `docs/adapter-authoring.md`.
- `git show a2ba09f9 --stat` and the diff of `mobile/app/.mutation-controller.json`.
- The tests: `core/src/test/kotlin/pl/rynasiewicz/mutationtesting/config/RepoConfigTest.kt`, `ui/src/test/kotlin/pl/rynasiewicz/mutationtesting/wizard/WizardEquivalenceTest.kt`.

## Rules for this repo

Use the Bash tool (Git Bash), forward slashes. Commits end with the `AI-Assisted: Claude` line. Stage only your own files: the working tree also holds
unrelated edits (`conductor/tracks.md`, `validation/dart/lib/discount.dart`) that are not yours. Never push to protected branches.
