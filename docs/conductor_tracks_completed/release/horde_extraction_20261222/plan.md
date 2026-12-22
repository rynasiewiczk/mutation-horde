# Plan: Finish the extraction from the monorepo

Spec: [spec.md](spec.md). Flow: manual. No task starts before the owner has approved the spec's Decisions and
answered its Open questions.

Every task is worked tests first where it changes code. Every task's commit carries its record (what changed, why,
what was verified) in the body and ends with `AI-Assisted: Claude`. "Read and recreate" means: read the monorepo
file, keep what holds for this repo, rewrite paths and names, and leave out monorepo-only content (spec Decision 1).

## Phase 0: Review

- [x] Task: Owner approves the spec's Decisions 1-7 and answers Open questions 1-4
    Tests: none (decision). Answers are written into spec.md (Decisions updated, `## Clarifications` logged) and committed before Phase 1.
    Human: the owner answered 2026-12-22.

## Phase 1: Repo hygiene

- [x] Task: Stop tracking machine files and fix `.gitignore`
    Tests: `git ls-files local.properties` is empty; `.gitignore` lists `local.properties` and `ui/out/`; `git check-ignore` matches `local.properties` and a path under `ui/out/` (Starter's cache and test runs, `ui/out/ide-tests/`).
    Note: owner said yes (Clarifications). The file stays on disk. The `mutation-reports/*` lines go with `run.sh` (Phase 3, "Drop the pre-controller scripts").
- [x] Task: Rename the Gradle root project to `mutation-horde`
    Tests: `settings.gradle.kts` has `rootProject.name = "mutation-horde"`; `./gradlew test` green; the plugin zip name and the `mutation-controller` launcher name are unchanged (checked in `ui/build/distributions/` and `cli/build/install/`).

## Phase 2: Tests that assume the monorepo

- [x] Task: Point `mutation.appDir` at a fixture in this repo, or remove it
    Tests: no `../../..` in `core/build.gradle.kts` or `ui/build.gradle.kts`; every test that read `mutation.appDir` either reads `validation/dart` or is removed with the next two tasks; `./gradlew test` green.
- [x] Task: Port or delete `RepoConfigTest`, `WizardEquivalenceTest` (+ `EquivalenceNormalisation.kt`) and `DartMutantDescriptorTest`'s hand-written-config case (Decision 6)
    Tests: for each, the commit body says ported (what it now checks, against which fixture file) or deleted (why nothing real is left); no `assumeTrue` on a monorepo path remains (`git grep -n "onlyInTheMonorepo\|mobile/app's own"` is empty); a ported wizard-equivalence test fails when the `validation/dart` hand-written config drifts from the wizard output (checked by a deliberate one-line edit, reverted).
- [x] Task: Fix `DartMutantAdapterContractTest` to run on `validation/dart`
    Tests: `./gradlew :ui:adapterContractTest --tests '*DartMutantAdapterContractTest'` passes with dart_mutant installed and skips with a message without it; no path above the repo root; it writes no row to a committed `HISTORY.md`.
- [x] Task: Fix `adapters/dart_mutant/test/jobs_option_test.dart` "controller config passes `${jobs}`"
    Tests: reads the bundled descriptor (`core/src/main/resources/adapters/dart_mutant.json`) or `validation/dart`'s config instead of `../../../../.mutation-controller.json`; `dart test` in `adapters/dart_mutant` green.

## Phase 3: Legacy scripts and spikes

- [x] Task: Move `history.dart` and `import_graph.dart` into the Dart adapter
    Tests: `adapters/dart_mutant/test/src/history_row_test.dart` imports the adapter's own copy; `import_graph_copy_test.dart` is removed (one copy left); `dart test` in `adapters/dart_mutant` green; `adapters/dart_mutant/lib/src/{history_row,import_graph}.dart` comments no longer name `tool/mutation/`.
- [x] Task: Drop the pre-controller scripts (Decision 7)
    Tests: `run.sh`, `run_test.sh`, `run_timings.sh`, `measure_folder.sh`, `tree.dart`, `mutation_tree.dart`, `stryker_report.dart`, `compare_runs.py`, `test_compare_runs.py` are gone; the commit body lists each with its disposition; `git grep -n "run\.sh\|tree\.dart"` finds no live reference (the hard-coded-scan allow-list and test data excepted); README's "Legacy dart_mutant scripts" section is removed; `.gitignore`'s `mutation-reports/*` and `!mutation-reports/HISTORY.md` lines are removed; `adapters/dart_mutant/test/support/flutter_outcomes/run.sh` either runs from the adapter directory or is removed.
- [x] Task: Keep only the live part of `spikes/`
    Tests: `spikes/stryker_net/fixture` is at `adapters/stryker_net/tests/fixture/` and `spikes/` is gone; and `ProcessHygieneTests.cs`, `ResolutionTests.cs`, `StrykerNetAdapterContractTest.kt` and `adapters/stryker_net/README.md` point there; the other spikes are removed; `dotnet test` in `adapters/stryker_net/tests` green (skips without dotnet are reported, not counted as green); README's layout table updated.

## Phase 4: Design record, known issues, process files

- [x] Task: Recreate ADRs 0027, 0029-0034 in `docs/adr/` as 0001-0007 (Decision 2)
    Tests: seven files numbered 0001-0007, file names kept from the monorepo, titles by subject; `git grep -n "ADR 00[23][0-9]"` is empty (every reference rewritten through the Decision 2 mapping, KDoc, docs and test names included); `./gradlew test` green after the rename; each is standalone (owner, Clarifications 2026-12-22): no origin line, no amendment log (amendments folded into the decision as it stands now), no monorepo track name, `mobile/app`, `tool/mutation/`, `Photomatch` or link into the monorepo (`git grep` empty under `docs/adr/`); no reference to an ADR amendment elsewhere; every `ADR 00xx` cited in code or docs resolves to a file (a small doc test, or a `Check:` grep in the commit body); README, `CONTEXT.md`, `adapter-authoring.md` and `adapters/pit/README.md` link to them instead of saying they stayed in the monorepo.
- [x] Task: Recreate the open controller findings as `docs/known-issues.md` (Decision 3)
    Tests: every entry marked `open` in `monorepo:mobile/app/docs/conductor_tracks/mutation-controller-findings.md` is re-checked against the current code and either carried over (symptom, evidence at this repo's paths, impact, suggested fix) or dropped with a reason in the commit body; `adapter-authoring.md` § 9 links it.
- [x] Task: Replace the `IDEAS.md` references
    Tests: `git grep -n "IDEAS.md"` is empty; each of the seven references (`validation/README.md`, `validation/IDE-CHECKLIST.md`, `validation/measurement/measure.py`) points at `docs/known-issues.md` or a GitHub issue, or the sentence is reworded to stand alone; `measure.py` tells the reader to open an issue instead of editing IDEAS.md.
- [x] Task: Conductor charter and track index (Decision 5)
    Tests: `docs/conductor_tracks/README.md` states the layout, the archive folder, the manual flow, TDD, the task record in the commit body and the `AI-Assisted: Claude` line; it lists this track and the release track; no reference to `tools.conductor_*` or orchestrated-flow skills.
- [x] Task: Root `CLAUDE.md` for this repo
    Tests: covers build and test commands (`./gradlew test`, `:ui:buildPlugin`, `:cli:installDist`, `adapterContractTest`, `testUi`, `validationTest`), the core/cli/ui boundary (ADR 0002: no IntelliJ type in `core`), the glossary rule (`CONTEXT.md` terms, `MutationTerms.kt`), the adapter-authoring guide rule, and "run `mutation-plugin-reviewer` once per track on the whole diff, and on any spec or plan"; nothing from the monorepo's Flutter or Photomatch rules.
- [x] Task: Recreate the agents and the `new-mutation-adapter` skill (owner: ok)
    Tests: `.claude/agents/{mutation-expert,mutation-plugin-reviewer,jetbrains-ux-expert}.md` and `.claude/skills/new-mutation-adapter/{SKILL.md,track-template.md}` exist; no `mobile/app`, `tool/mutation/`, `conductor_audit`, `conductor-track` or `IDEAS.md` in them; the skill writes tracks under `docs/conductor_tracks/adapters/` in manual flow; the reviewer's scope paths are `ui/`, `adapters/` and `core/.../{console,runconfig,toolwindow}/`.
- [x] Task: Reword the remaining monorepo comments and usage strings
    Tests: `git grep -n "mobile/app\|tool/mutation"` outside test data, the hard-coded-scan allow-list and `CONTEXT.md`'s origin line is empty (`validation/*.py`, `validation/*.sh`, `MutationTerms.kt`, the PIT Gradle preset comment); `python -m unittest validation/test_check.py validation/test_gate.py validation/test_validate.py` green.

## Phase 5: CI

- [x] Task: PR workflow `.github/workflows/ci.yml`
    Tests: on pull requests and pushes to `main`: `./gradlew test` on Ubuntu and Windows (JDK 21 Temurin); Dart adapter `dart test` after `dart pub get`; StrykerJS adapter `node --test`; Python `unittest` of `validation/`; permissions `contents: read`; no secrets used; green on a first PR.
- [x] Task: `testUi` job, recreated from `monorepo:.github/workflows/mutation-testui.yml` and the IDE-tests track's open Phase 4
    Tests: `:ui:testUi` on Ubuntu (xvfb) and Windows; Starter cache at `out/ide-tests/cache` (repository root; the first CI run showed Starter writes there, not under `ui/`) keyed by OS, IDE version and `ui/build.gradle.kts`; IDE logs, screenshots and reports uploaded on failure only, never the cache; pnpm on PATH for the wizard scenario; `-PintegrationIde` never selected; 45-minute timeout; a deliberately failing scenario on a throwaway branch uploads the log artifact.
    Done 2026-12-22: green on PR #1 (run 51051379796, all seven jobs); the throwaway PR #2 uploaded `testui-logs-Windows` with `idea.log` and screenshots. CI found and the track fixed: missing executable bits (`gradlew`, PIT listener `gradlew`, scripts), the shard-lock pid offset on Linux, stale jvm patches, a Windows-only `FingerprintTest`, StrykerJS failing from an 8.3 short path, and the Windows runner's 1024x768 screen; Starter writes to `out/ide-tests` at the repository root. Suite time: about 28 minutes on Windows, 24 on Linux.
    Note: the IDE-tests track's remaining items that are not CI (coverage rule into the release track, its own reviews) go to the release track's task list in Phase 6.

## Phase 6: Release track handover

- [x] Task: Recreate the release track here (Decision 4)
    Tests: `docs/conductor_tracks/release/horde_release_<date>/` with spec.md (the decisions Phases 5-7 rely on: CI release gates, signing, listing, changelog, schemas, first publication) and plan.md (Phases 5-7 open tasks, paths rewritten for this repo, Phase 4 replaced by a pointer to this track, the IDE-tests track's leftover items added); `wayfinder/map.md` carried over only as far as the plan cites it; the monorepo-only Phase 7 task is marked "owner, in the monorepo".
- [x] Task: List the monorepo follow-ups for the owner
    Tests: the track's report (in this plan's final section) lists, with exact paths: ADR stubs pointing here; release and IDE-tests track pointers; removing `.github/workflows/mutation-testui.yml`, the reviewer rule in `mobile/app/CLAUDE.md`, the plugin-version hook and the `.mutation-controller.json` pre-commit guard; and deleting `tool/mutation/` after the first publication (release track Phase 7). Nothing in the monorepo is changed by this track.

## Phase 7: Close

- [x] Task: `mutation-plugin-reviewer` on the whole track's diff; act on its "Consults required" line
    Tests: none (review).
    Done 2026-12-22 on `fd2ed246..8dfac89a`: approve with changes; five findings, one "no coverage lost" confirmation; Consults required: none.
- [x] Task: Address review findings
    Tests: (1) StrykerJS from an 8.3 short path: every `planReady` and `mutantTested` event names `src/math.js` and `runFinished.report` is workspace-relative (`short-path.test.mjs` red, then green; `node --test` 93/93); (2) ADR 0001 and ADR 0007 no longer state the Verifier, IDEA newest in `testUi` or the 15-minute budget as current fact, and the release plan's Verifier, `testUi` newest and budget tasks check the wording goes when they land; the PR workflow task runs `short-path.test.mjs` on Windows; (3) no personal machine path in the tree (`git grep` for the user folder and drive paths is empty); (4) the stale `handoff.md` is deleted; (5) an adapter's root `tests/` is left out of the bundle (`AdapterBundleTest`, `BundledAdaptersTest`; `./gradlew test` green).
- [x] Task: Final check from a clean clone
    Tests: `git clone` into a temp dir whose path holds a space; `./gradlew test` and `./gradlew :ui:buildPlugin` green with no monorepo next to it; `git grep -n "mobile/app\|tool/mutation\|Photomatch"` shows only test data, the scan allow-list and the documented origin lines; the track moves to `docs/conductor_tracks_completed/release/`.
    Done 2026-12-22: clone of `b31cb8af` into a folder named `clean clone`, no monorepo beside it; `./gradlew test :ui:buildPlugin` green (`ui-1.0.0-dev.b31cb8a.zip`); `git grep` hits are test data (`DiffRunTest`, `shards_test.dart`, `spec-example.json`, ...), the `HardCodedScanTest` allow-list, and this track's and the release track's records of the extraction.

## Monorepo follow-ups (for the owner)

Collected 2026-12-22 by reading the monorepo (`<monorepo root>`); nothing there was changed by this
track. Paths are relative to the monorepo root. This repository's URL is the vendor URL in `plugin.xml`
(`https://github.com/rynasiewiczk/mutation-horde`).

**Now (any time after this track closes)**

1. **ADR stubs.** Replace the body of each with a one-line pointer to this repository's file (title kept):
   `docs/adr/0027-mutation-testing-controller.md` → `docs/adr/0001-mutation-testing-controller.md`;
   `0029-mutation-controller-headless-cli.md` → `0002-...`; `0030-mutation-file-level-reuse.md` → `0003-...`;
   `0031-mutation-partial-runs-and-ratchet-comparability.md` → `0004-...`; `0032-mutation-contract-compatibility.md`
   → `0005-...`; `0033-mutation-config-version-2-inline-marker-description.md` → `0006-...`;
   `0034-ide-integration-tests-starter-driver.md` → `0007-...`. `0028-orchestrated-track-flow.md` stays as it is.
2. **Release track pointer.** `mobile/app/docs/conductor_tracks/mutation-controller/mobile_mutationrelease_20261122/plan.md`:
   Phase 4 → "done by `horde_extraction_20261222` in mutation-horde"; Phases 5-7 → "continued in mutation-horde as
   `docs/conductor_tracks/release/horde_release_20261222/`", except Phase 7 "Delete `tool/mutation/` here", which stays
   (item 8). Its entry in `conductor/tracks.md` (the "Mutation Test Runner public release" line) gets the same note.
3. **IDE-tests track pointer.** `mobile/app/docs/conductor_tracks/mutation-controller/mobile_mutationidetests_20261210/plan.md`
   Phase 4: the CI job is done in mutation-horde (`.github/workflows/ci.yml`, job `testUi`); the coverage rule was
   written into the release plan's Phase 3 on 2026-12-19; the `-PintegrationIde=WS|RD` profile, the budget and the
   track's reviews continue in `horde_release_20261222` Phase 5b. The track can then close and move to
   `mobile/app/docs/conductor_tracks_completed/mutation-controller/`, with its `conductor/tracks.md` entry ticked.
4. **Findings log pointer.** `mobile/app/docs/conductor_tracks/mutation-controller-findings.md`: a line at the top
   saying open controller gaps are tracked in mutation-horde's `docs/known-issues.md`.
5. **Remove `.github/workflows/mutation-testui.yml`.** Recreated here as the `testUi` job of `ci.yml`; it only runs on
   `mobile/app/tool/mutation/**`, which nobody edits after the extraction.
6. **Remove the plugin-version hook.** `.claude/hooks/plugin-version-bump.mjs` (enforces the dropped `x.y.z+w` scheme)
   and its registrations at `.claude/settings.json:51` and `mobile/app/.claude/settings.json:51`.
7. **Remove the `.mutation-controller.json` pre-commit guard.** `.githooks/pre-commit` holds only that guard (it runs
   `RepoConfigTest` when `mobile/app/.mutation-controller.json` is staged): delete the file; `.githooks/commit-msg`
   stays. `RepoConfigTest` is ported here as `DartFixtureConfigTest` and checks `validation/dart`.

Also seen: `mobile/app/docs/conductor_tracks/mutation-controller/mobile_mutationsetupproblems_20261221/` has every task
ticked but is still active and unticked in `conductor/tracks.md`; close it there when convenient.

**After the first publication (release track `horde_release_20261222` Phase 7, owner, in the monorepo)**

8. **Delete `mobile/app/tool/mutation/`** in one commit, with:
   - the reviewer rule in `mobile/app/CLAUDE.md` (the "**Mutation plugin:** run the `mutation-plugin-reviewer`
     agent..." bullet, lines 221-224);
   - the `tool/mutation/**` excludes in `mobile/app/analysis_options.yaml` (lines 19-21);
   - the plugin-dev agents and skills, now maintained here: `.claude/agents/{mutation-expert,mutation-plugin-reviewer,jetbrains-ux-expert}.md`,
     `mobile/app/.claude/skills/new-mutation-adapter/` and the obsolete `mobile/app/.claude/skills/mutation-status/`
     (keep any agent `mobile/app` still uses for its own dogfooding);
   - the release and IDE-tests tracks moved to `mobile/app/docs/conductor_tracks_completed/mutation-controller/`
     and `conductor/tracks.md` updated.
   Then `mobile/app` runs a mutation run from the Marketplace-installed plugin, and `flutter analyze` and
   `flutter test -r failures-only` are clean.
