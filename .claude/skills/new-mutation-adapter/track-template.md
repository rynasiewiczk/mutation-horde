# Adapter track template

The phases, rules and definition of done every generated adapter track carries. Contract details come from
`docs/adapter-authoring.md`; cite its sections in the plan rather than copying them, except where the spec must
quote a decision or the definition of done verbatim.

## Size class

Measure the reference adapters by lines, tests included, when you write the spec, with
`git ls-files adapters/<name> | xargs cat | wc -l` from the repository root (a `find` over source extensions
undercounts), and state the numbers you measured.

- **Cooperative**: the tool has hooks (a listener or reporter API, or a complete report), so the adapter is a
  thin translator. PIT, Stryker.NET and StrykerJS are this class.
- **Hostile**: no hooks, so the adapter needs shims, events reconstructed from diffs, or shards. dart_mutant is
  this class, several times larger.

For a hostile tool the spec says so in its Goal and lists what the shims must do, so the owner can decide at the
P1 gate whether the adapter is worth its size.

## Rules the spec states (in its Decisions, cited by number from the plan)

1. Controller or schema changes only as **generic, adapter-neutral extensions**, each recorded by updating ADR 0001
   (`docs/adr/0001-mutation-testing-controller.md`; guide, section 8). No per-adapter literal in controller code
   (`HardCodedScanTest`).
2. A controller gap found during the track is **added to `docs/known-issues.md`** (symptom, evidence, impact,
   suggested fix), not fixed in the track, unless it is such a generic extension.
3. The rerun argv is contract (guide, section 3, "Rerun argv"). An adapter declaring `mutantTarget` accepts it.
4. The adapter's `describe` id equals its folder name and its descriptor's `adapter` field.
5. Manual flow: each task is worked tests first; its commit body records what changed, why, and what was
   verified, and ends with `AI-Assisted: Claude`; work stops at each phase boundary for the owner.

## Phases

Every phase needs at least two tasks or a `Human:` line. Every task carries a `Tests:` line naming concrete
cases, including the tool's edge outputs (empty output, duplicate items, missing report). Every phase that
changes code ends with a `mutation-expert` review of the phase's diff and an "Address P<n> review findings" task,
not only where it is written out below.

- **P0 Review.** `mutation-expert` and `mutation-plugin-reviewer` review spec.md and plan.md; then an "Address
  P0 review findings" task. Put the missing-toolchain `Human:` items from research here.
- **P1 Spike.** A fixture project next to the adapter's tests (pattern: `adapters/stryker_net/tests/fixture/`)
  covering the tool's edge cases; scripted real-tool runs with saved evidence (pattern:
  `adapters/stryker_net/spike/`, `run_spike.sh` and `evidence/<tool version>/`); the version floor. Last task: a
  **go/no-go gate** that records the measured feasibility matrix and size class in the spec's "Verification
  results" and stops for the owner when a capability research called feasible is not, or the size class turns
  hostile.
- **P2 Adapter**, in `adapters/<folder>/`, in the target ecosystem's language:
  - `describe`;
  - `listTargets`, then `listImports` (both needed for reuse; ADR 0003);
  - `run`: events, report, status mapping (every status listed in `Tests:`);
  - failure paths: every path still emits `runFinished`;
  - `cleanup`;
  - native unit tests;
  - a `@Tag("adapter")` contract test class in `ui/src/test/kotlin/pl/rynasiewicz/mutationtesting/adapters/`,
    reusing the fixture and skipping when the toolchain is missing (run by `./gradlew :ui:adapterContractTest`);
  - review (`mutation-expert` on the phase diff) and an "Address P2 review findings" task.
- **P3 Wizard:**
  - the descriptor in `core/src/main/resources/adapters/<id>.json`, added to `index.json`;
  - a naming preset if the language is new (`core/src/main/resources/presets/naming/<lang>.json`,
    `presets/naming.json`, and the preset list in `core/src/main/resources/schema/mutation-controller.schema.json`);
  - the descriptor's `gitignore` folders the tool writes when run by hand;
  - wizard fixtures `core/src/test/resources/wizard-fixtures/<id>/<case>/` (`WizardFixturesTest` requires them);
  - every hard-coded descriptor list found by the SKILL step 6 grep, by file.
- **P4 Docs:**
  - the adapter README, with the sections the existing adapter READMEs under `adapters/` carry (behaviour to know,
    capabilities, reuse, mutator selection, tests, limits);
  - the Adapters table in `README.md`;
  - an update to ADR 0001 for each generic extension;
  - `CONTEXT.md` terms;
  - `docs/adapter-authoring.md` updated if the contract grew (the reference-adapter table at its top included);
  - `docs/known-issues.md` entries for the gaps found (rule 2).
- **Last phase (Close):** `mutation-plugin-reviewer` on the whole track diff, then act on its "Consults
  required" line; address its findings; move the track to `docs/conductor_tracks_completed/adapters/` and update
  the index in `docs/conductor_tracks/README.md`.

## Definition of done

Copy the guide's "Definition of done for an adapter track" (section 7) into the spec, verbatim, as of the day you
write it.
