# Specification: Finish the extraction from the monorepo

Track: `horde_extraction_20261222`. Companion plan: [plan.md](plan.md).

**Status: approved by the owner 2026-12-22 (Decisions confirmed, Open questions answered; see Clarifications).**

**Flow:** manual

Why manual: this repo has no Conductor tooling yet (`tools.conductor_audit`, `conductor-task`, `conductor-track`), and
several tasks are owner decisions (what to drop, the CI matrix, the repo's process files).

Paths are relative to this repository's root. "The monorepo" is the Photomatch repository the plugin was developed
in; its copy lived at `mobile/app/tool/mutation/`. Monorepo paths are written `monorepo:<path>`. Terms follow
[`CONTEXT.md`](../../../../CONTEXT.md).

## Origin

The monorepo's release track `mobile_mutationrelease_20261122` planned the extraction as its Phase 4. The repository
exists now (commits `fca29c07`..`fd2ed246`): the code under `tool/mutation/` was carried over, the LICENSE was added,
tests that need the monorepo skip, and the READMEs were rewritten for the standalone layout. The rest of Phase 4, and
everything the code still assumes about the monorepo, is not done. This track finishes it. The release track's later
phases (CI gates, listing, first publication) then continue here, not in the monorepo.

## Inventory (2026-12-22)

**In sync.** Every file under `monorepo:mobile/app/tool/mutation/` matches this repo, apart from the extraction edits
themselves (docs, vendor URL, personal paths replaced with `alice`, skips) and line endings. No code needs to be pulled
over.

**Present only in the monorepo, needed here:**

| Monorepo item | Why it is needed | Disposition |
|---|---|---|
| `docs/adr/0027`, `0029`-`0034` (7 ADRs on the controller, CLI, reuse, partial runs, contract compatibility, configVersion 2, IDE tests) | Cited by number in KDoc, `CONTEXT.md`, READMEs, `adapter-authoring.md`; the design record of the contract | Recreate in `docs/adr/` (Decision 2) |
| `mobile/app/docs/conductor_tracks/mutation-controller-findings.md` (open controller gaps, with evidence) | `adapter-authoring.md` § 9 sends adapter authors to it | Recreate as `docs/known-issues.md` with the open entries only (Decision 3) |
| Release track `mutation-controller/mobile_mutationrelease_20261122/` (Phases 4-7 open, `wayfinder/` decision record) | Its remaining phases happen in this repo | Move here, trimmed to the open phases (Decision 4) |
| IDE-tests track `mobile_mutationidetests_20261210/` (Phase 4 open: the CI job) | Its remaining phase happens in this repo | Fold its open tasks into this track's CI phase; the done phases stay in the monorepo |
| `.github/workflows/mutation-testui.yml` | `:ui:testUi` in CI; the file itself says "to be folded into the release track's PR workflow after its extraction" | Recreate as this repo's PR workflow (Phase 4) |
| `.claude/agents/mutation-expert.md`, `mutation-plugin-reviewer.md`, `jetbrains-ux-expert.md` | The release spec moves them; the reviewer is a standing rule for every plugin change | Recreate in `.claude/agents/` with this repo's paths |
| `mobile/app/.claude/skills/new-mutation-adapter/` | The release spec moves it; it reads `adapter-authoring.md` | Recreate in `.claude/skills/`, track output under `docs/conductor_tracks/adapters/` |
| `CLAUDE.md` rule "run `mutation-plugin-reviewer` once per track" (`monorepo:mobile/app/CLAUDE.md`) | Process rule for this code | New root `CLAUDE.md` for this repo |
| Conductor process (`monorepo:conductor/workflow.md`, track layout) | This track and the moved release track need a home and a charter | Minimal: `docs/conductor_tracks/` with a README charter (Decision 5) |

**Present only in the monorepo, not carried over:**

- `mobile/app/.claude/skills/mutation-status/`: reads `tree.dart` of the pre-controller plugin; the Explorer and
  Copy as Prompt cover it (release spec: "skills/agents move except `mutation-status`").
- `.claude/hooks/plugin-version-bump.mjs`: enforces the old `x.y.z+w` scheme; `ui/gradle.properties` is plain SemVer
  now and a release passes `-PreleaseVersion` from the tag.
- `.githooks/pre-commit`: guards `monorepo:mobile/app/.mutation-controller.json` for `RepoConfigTest`, which skips here.
- The completed mutation tracks (`conductor_tracks_completed/mutation-controller/`, 34 tracks): history, cited from
  ADRs by name only. They stay in the monorepo; Decision 2 says how the ADRs refer to them.
- `IDEAS.md`, `ROADMAP.md`, `docs/handoff-failing-repo-config-tests.md`, `docs/marketplace-readiness-review.md`:
  deleted here on purpose by the owner in `fd2ed246`. Not restored. The open backlog items become GitHub issues in the
  release track's post-publish checklist.

**Present here, but tied to the monorepo layout:**

- Breaks: `ui/.../adapters/DartMutantAdapterContractTest.kt` (runs against `../../..` as the Photomatch app, no skip:
  `adapterContractTest` fails); `adapters/dart_mutant/test/jobs_option_test.dart:46` (reads `../../../../.mutation-controller.json`, outside the repo).
- Points outside the repo: `mutation.appDir` = `../../..` in `core/build.gradle.kts:30` and `ui/build.gradle.kts:101`.
- Skip forever (test nothing here): `RepoConfigTest`, `WizardEquivalenceTest` (+ `EquivalenceNormalisation.kt`),
  `DartMutantDescriptorTest` "matches the hand-written config".
- Dead references to the deleted `IDEAS.md`: `validation/README.md:90`, `:106`; `validation/IDE-CHECKLIST.md:37`, `:39`,
  `:60`; `validation/measurement/measure.py:13`, `:294`.
- Legacy pre-controller scripts at the root: `run.sh`, `run_test.sh`, `run_timings.sh`, `measure_folder.sh`, `tree.dart`,
  `mutation_tree.dart`, `stryker_report.dart`, `history.dart`, `import_graph.dart`, `compare_runs.py`,
  `test_compare_runs.py`. `history.dart` and `import_graph.dart` are read by the Dart adapter's tests.
- Monorepo wording in comments and usage strings: `validation/*.py`, `validation/*.sh`, `MutationTerms.kt:3`,
  `adapters/dart_mutant/lib/src/{history_row,import_graph}.dart`, `adapters/dart_mutant/test/support/flutter_outcomes/run.sh`,
  the PIT Gradle preset comment.
- Repo hygiene: `local.properties` (machine `sdk.dir`) is committed; `.gitignore` lacks `local.properties`, `ui/out/`
  (Starter's IDE cache), and still carries `mutation-reports/*` for `run.sh`; `rootProject.name` is `dart-mutation-testing`.
- `spikes/`: `spikes/stryker_net/fixture` is a live test fixture (Stryker.NET adapter tests, `StrykerNetAdapterContractTest`);
  nothing under `adapters/` cites `spikes/strykerjs/evidence/`; the rest is not referenced by any build or test.

## Goal

A clean clone of this repository builds, tests and documents itself without the monorepo: no test, script, doc or
process file assumes `mobile/app`, every cited ADR and process rule exists here, and the release track continues here.

## Decisions (proposed; the owner confirms)

1. **Nothing is copied blindly.** Each item is read, then recreated with this repo's paths and only the parts that
   still hold. Monorepo-only content (Photomatch, `mobile/app`, Flutter app rules, conductor cost tooling) is left out.
2. **ADRs are renumbered from 0001.** The seven carried-over ADRs become `docs/adr/0001-...` to `0007-...` in their
   monorepo order: 0027 → 0001, 0029 → 0002, 0030 → 0003, 0031 → 0004, 0032 → 0005, 0033 → 0006, 0034 → 0007. None
   mentions its origin: each is rewritten as a standalone record of the decision as it stands now, with its
   amendments folded into the body and no amendment log, track names or monorepo references (Clarifications,
   2026-12-22). Every `ADR 00xx` reference in code and docs (about 90) is rewritten to the new number in the same
   task. 0028 (orchestrated track flow) is not carried over: it is about the monorepo's Conductor tooling.
3. **Known issues, not a findings log.** Only open entries move, each re-checked against the current code; fixed or
   won't-fix entries stay in the monorepo.
4. **The release track moves as a new track here** (`docs/conductor_tracks/release/horde_release_<date>/`) with its open
   Phases 5-7 and the parts of the spec and `wayfinder/map.md` they depend on. Phase 4 of the release track is
   replaced by this track; Phase 3 (dogfooding) is done and stays in the monorepo. Its Phase 7 task "Delete
   `tool/mutation/` here" is a monorepo action: it stays a task, marked as performed by the owner in the monorepo.
5. **Conductor here is files only.** `docs/conductor_tracks/<group>/<track_id>/{spec.md,plan.md}`, archived to
   `docs/conductor_tracks_completed/`, with a short README charter (TDD, task record in the commit body, manual flow).
   The audit, gates and orchestrated-flow tooling are not carried over.
6. **Monorepo-only tests:** `RepoConfigTest`, `WizardEquivalenceTest` and the hand-written-config case of
   `DartMutantDescriptorTest` are ported to the `validation/dart` fixture where they still test something real (the
   wizard reproduces a hand-written config; the spec's hard-coded areas have config values), otherwise deleted. Never
   left as permanent skips.
7. **Legacy scripts are dropped,** except what the Dart adapter needs: `history.dart` and `import_graph.dart` move into
   `adapters/dart_mutant/` and the copy test goes. `spikes/stryker_net/fixture` moves to
   `adapters/stryker_net/tests/fixture/` next to the tests that use it; `spikes/` is removed.

## Open questions for the owner

All answered 2026-12-22; see Clarifications.

## Out

- Phases 5-7 of the release work themselves (CI release gates, listing, signing, first upload): this track only moves
  them here.
- Any change to the monorepo. Stubs there (ADR pointers, track pointers, deleting `tool/mutation/`) are listed for the
  owner, not performed.
- New features or behaviour changes in the controller, plugin or adapters.

## Clarifications

- 2026-12-22, ADR numbering: renumber from 0001 (owner: "start from 1"). Decision 2 rewritten; the Phase 4 ADR task
  includes rewriting every reference.
- 2026-12-22, Stryker.NET fixture: move it to `adapters/stryker_net/tests/fixture/` and remove `spikes/` (owner: "use
  your recommendation"). Decision 7 updated.
- 2026-12-22, `local.properties`: remove it from the index and ignore it (owner: yes).
- 2026-12-22, agents and skill: carry `mutation-expert`, `mutation-plugin-reviewer`, `jetbrains-ux-expert` and
  `new-mutation-adapter` into `.claude/`, public with the repo (owner: ok).
- 2026-12-22, ADR form (during Phase 4): the carried-over ADRs are standalone documents (owner: "ADRs should be
  rewritten to be an independent, standalone document, without mentions about origin project, without amendments").
  No origin line, no dated amendments (folded into the decision as it stands now), no monorepo track names or paths.
  Later contract changes update the ADR in place or add a new ADR; references to an ADR's amendments are reworded.
  Decision 2 and the Phase 4 ADR task updated.
- 2026-12-22, CI Dart SDK (Phase 5): `dart-lang/setup-dart@v1` in `ci.yml` (owner: recommended option). CI
  verification (Phase 5): push `chore/finish-extraction`, open a draft PR against `main`, and push a throwaway branch
  with a deliberately failing `testUi` scenario to check the log upload (owner: "Push + PR + throwaway").
