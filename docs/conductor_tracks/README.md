# Conductor tracks

How work is planned and recorded in this repository. Conductor here is files only: a spec and a plan per unit of
work, kept in the repo, worked by hand. There is no audit, gate or orchestration tooling.

## Layout

- A **track** is one coherent unit of work (a feature, a fix, an adapter): `docs/conductor_tracks/<group>/<track_id>/`
  holding `spec.md` (what and why, the Decisions, `## Clarifications`) and `plan.md` (phases of tasks). A track may
  add supporting files (`handoff.md`, research notes) next to them.
- A **group** is a kebab-case folder named for the area the track targets (`release`, `adapters`, ...). A folder
  with a `plan.md` is a track; one without is a group. Reuse a group when the area fits; ask the owner before
  creating a new one.
- A **track id** is `horde_<topic>_<YYYYMMDD>` (the day the track was created) and is unique across both folders.
- **Archive.** When a track's last phase is closed, it moves to `docs/conductor_tracks_completed/<group>/<track_id>/`
  and its row below moves to "Completed".

## Flow: manual

Every track declares `**Flow:** manual` in its spec header. The owner prompts each task and each phase; no tool runs a
track on its own.

1. **Spec, then plan, then code.** The owner approves the spec's Decisions and answers its Open questions before the
   plan is worked. The plan is the source of truth: work that is not in it is either added to it first or left out.
2. **One task at a time, tests first.** A task is one checkbox:

   ```
   - [ ] Task: <what>
       Tests: <the cases or checks the task must satisfy>
       Note: <optional context>
   ```

   The `Tests:` line is the task's acceptance criteria; a task with nothing testable says `Tests: none` and why.
   Where the task changes code, write the failing test first, make it pass, then refactor. Tick the box only when
   its `Tests:` line holds.
3. **The task record is the commit body.** Each task's commit says what changed, why, and what was verified (the
   commands run and their result, and any check that was skipped and why). Every commit ends with the line
   `AI-Assisted: Claude` when an agent made or helped make it.
4. **Clarifications feed back.** An answer the owner gives mid-task goes into `spec.md` (Decisions or the
   `## Clarifications` log, dated) before more code is written.
5. **Stop at every phase boundary.** When a phase's last task is ticked, summarise it and wait for the owner to
   check it before starting the next phase.
6. **Review.** Run the `mutation-plugin-reviewer` agent once per track on the whole diff, and on any spec or plan
   (see the root [`CLAUDE.md`](../../CLAUDE.md)).

Commits go to a feature branch, never straight to `main`.

## Tracks

### Active

| Track | Group | Status | Summary |
|---|---|---|---|
| [`horde_release_20261222`](release/horde_release_20261222/plan.md) | release | planned | The release work's open phases (CI release gates, IDE-tests leftovers, listing, changelog, signing, first publication); the extraction track is closed. |

### Completed

| Track | Group | Status | Summary |
|---|---|---|---|
| [`horde_extraction_20261222`](../conductor_tracks_completed/release/horde_extraction_20261222/plan.md) | release | done 2026-12-22 | Finish the extraction from the Photomatch monorepo: repo hygiene, tests and docs that assumed the monorepo, design record, process files, CI. |

Tracks completed before the extraction stay in the monorepo and are cited by name only.
