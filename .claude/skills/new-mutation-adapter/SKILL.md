---
name: new-mutation-adapter
description: Research a mutation tool for a language or framework and write a manual-flow Conductor track (spec.md, plan.md) that builds its Mutation Horde adapter. Output is the track only; the adapter is built later, task by task, by working the plan.
disable-model-invocation: true
argument-hint: <language|framework>
---

# New mutation adapter

Turns `/new-mutation-adapter <language|framework>` into a track (`spec.md`, `plan.md`) for one adapter that wraps
one mutation tool. You write the track; you build nothing. The owner works it later, one task at a time.

The **contract** (commands, events, capabilities, variables, descriptor fields, tests, definition of done) lives
in `docs/adapter-authoring.md` and the schemas it cites. Read it from there every run; this skill holds only the
process. Paths are relative to the repository root.

The owner stops you twice: at step 4 (tool choice) and at step 7 (commit).

## 1. Read the contract fresh

Read `docs/adapter-authoring.md`, then every schema and source file it names as the home of a contract set: the
controller schemas under `core/src/main/resources/schema/`, the `Capability` enum (`config/MutationConfig.kt`),
`Variables.KNOWN` (`config/Variables.kt`), the controller's `MUTATION_*` constants (`controller/CommandRunner.kt`,
`controller/MutatorEnv.kt`); Kotlin paths under `core/src/main/kotlin/pl/rynasiewicz/mutationtesting/`. Also read
`CONTEXT.md` (use its terms, avoid its _Avoid_ words), `docs/known-issues.md` (open controller gaps) and
`docs/adr/0001-mutation-testing-controller.md`.

Done when you hold the full capability list, event types, descriptor fields, variables and env vars as the code
states them, and have listed every one the guide fails to explain (drift). Drift goes into the spec's "Open
questions" and into your final message.

## 2. Find candidate tools

List the mutation tools for the argument. Check the Adapters table in `README.md` and `adapters/` first (an
adapter may already exist), then search. Use **primary sources only**: the tool's official docs, its source at a
pinned tag, its issue tracker. Each claim carries URL + version (+ commit for source).

Compare candidates on:

- maintenance (last release, open-issue activity);
- live per-mutant event source: a listener or plugin API, or end-of-run report only;
- per-test data (`killedBy` / `coveredBy`);
- mutator selection, and whether it is `generation` or `pre-test-filter` (guide, section 5);
- diff / changed-lines and incremental support;
- Windows support;
- licence;
- report format: the Stryker mutation-testing-report-schema, or a conversion.

Also record each candidate's defaults that decide whether the report and events exist at all (which reporters or
outputs are on by default, where the tool's sandbox or temp output goes), and mark every claim you have not
verified as unverified, so the expert review can resolve it.

Done when every candidate has every row filled with a sourced value or "unknown (searched: <where>)".

## 3. Expert review

Run the `mutation-expert` agent on the comparison. Give it the table and sources, not your preference. Fold its
corrections into the table; note any disagreement you keep and why.

## 4. STOP: the owner picks the tool

Show the table, the expert's verdict and your recommendation. Wait for the choice.

## 5. Deep research

On the chosen tool, at a pinned version (the existing adapter READMEs pin theirs). Every claim: URL + version +
commit. This becomes the spec's "Research" section. Cover:

- **Capability feasibility matrix**: every capability in the enum, yes or no, each "no" with its reason.
- Live-event source, status mapping onto the report schema (every status), cancellation and `cleanup`, whether
  it mutates in place.
- **Implementation language**: always the target ecosystem's, tested with its native framework.
- Internal module layout of the adapter.
- **Size class**: cooperative or hostile, as defined in [`track-template.md`](track-template.md).
- **Existing spike or prototype code**: if the repo already has one for this tool, check it line by line against
  the guide (section 2: events the contract forbids or names differently, such as a fabricated `mutantStarted`).
  Say what it proves and what it does not.
- **Toolchain on this machine**: probe each tool's version. Each missing one becomes a `Human:` item with an
  install hint (docs link, exact command). Never install an SDK or tool yourself.

Done when no capability row and no status lacks a source.

## 6. Write the track

Directory: `docs/conductor_tracks/adapters/horde_<tool>_<YYYYMMDD>/` (today's date; `<tool>` lowercase, no
separators). Write `spec.md` and `plan.md`.

- **Spec**: Track id, a link to the plan, `**Flow:** manual` on a line of its own, Goal, Decisions (the rules
  from `track-template.md` and the choices from step 5, numbered), Research (step 5, with sources), Open
  questions (the drift list among them), Out, and Definition of done.
- **Plan**: the style of the tracks already under `docs/conductor_tracks/` and `docs/conductor_tracks_completed/` (for example
  `docs/conductor_tracks_completed/release/horde_extraction_20261222/plan.md`):
  - a header line `Spec: [spec.md](spec.md). Flow: manual.`, then the working rules: every task is worked tests
    first; every task's commit carries its record (what changed, why, what was verified) in the body and ends with
    `AI-Assisted: Claude`; work stops at each phase boundary until the owner says to go on;
  - `## Phase N: <name>` headings; tasks as `- [ ] Task: <imperative>`, each followed by an indented `Tests:` line
    naming concrete, checkable cases, and `Human:` or `Note:` lines where needed.
- Phases, rules and definition of done: [`track-template.md`](track-template.md). Fill it from step 5's evidence;
  cite the spec's Decisions by number in the tasks that depend on them.
- **Hard-coded descriptor lists**: grep `core/src/test` and `ui/src/test` for existing descriptor ids
  (`stryker-net`, `pit-gradle`, `dart_mutant`, `strykerjs-js`). A file that mentions two or more of them is a
  hard-coded list: name each in the wizard phase's `Tests:` lines. Check the files that mention only one id and
  leave them out unless they list every descriptor.

Done when every task has a `Tests:` line, every phase has at least two tasks or a `Human:` line, and
`git grep` finds no path in the track that does not exist (other than the paths the track creates).

## 7. Register and commit

Add the track to the track index in `docs/conductor_tracks/README.md` (same entry shape as its neighbours,
linking the directory). Then ask the owner before committing. On yes: create branch `mutation-adapter-<tool>` from
the current branch and make one commit holding the track directory and the index entry. The message carries the
session's Co-Authored-By line and ends with `AI-Assisted: Claude` as its last line. Never push to a protected branch, never merge.

Final message: the track path, the chosen tool, its size class, the `Human:` items, and the drift list from
step 1.
