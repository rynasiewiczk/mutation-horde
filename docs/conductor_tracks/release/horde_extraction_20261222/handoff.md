# Handoff: finish the extraction from the monorepo

Written 2026-12-22 for a fresh agent. Track `horde_extraction_20261222`: read [spec.md](spec.md) and
[plan.md](plan.md) first; this file only adds what they do not say.

## State

- Branch `chore/finish-extraction` (from `main` at `fd2ed246`), not pushed.
- Phase 0 is done: the owner approved the spec and answered the four open questions (spec § Clarifications).
- Phase 1 is done (2026-12-22): `0fe165d4` untracks `local.properties` and ignores it and `ui/out/`; `f0ddf865`
  renames the root project to `mutation-horde` (`./gradlew test :ui:buildPlugin :cli:installDist` green).
- Phase 2 is done (2026-12-22): `57e89430` ports `WizardEquivalenceTest` (now in `core`) and `RepoConfigTest`
  (now `DartFixtureConfigTest`) to `validation/dart` via `mutation.dartFixtureDir`; `7d6aeced` runs
  `DartMutantAdapterContractTest` on a scratch git copy of `validation/dart`; `0dc351ce` points
  `jobs_option_test.dart` at the bundled descriptor.
- Phase 3 is done (2026-12-22): `bf9edc17` moves `history.dart` to `adapters/dart_mutant/test/support/` and drops
  the root `import_graph.dart` copy; `5442a441` drops the pre-controller scripts; `2cf5ae92` moves the Stryker.NET
  fixture and its `dotnet-tools.json` to `adapters/stryker_net/tests/` and removes `spikes/`.
- Phases 4 and 5 are done (2026-12-22): design record and process files; CI in `.github/workflows/ci.yml`, green
  on draft PR #1 (`chore/finish-extraction` pushed). Throwaway PR #2 (`throwaway/ci-testui-failure`) served the
  log-upload check.
- **Phase 6 is not started. Do not start a phase without the owner's go-ahead,** and stop at every phase boundary
  for them to check (conductor rule).

## The two repositories

| | Path | Role |
|---|---|---|
| This repo | `F:\Projects\mutation-horde` | Mutation Horde: IntelliJ plugin (`ui/`), headless controller (`core/`), CLI (`cli/`), adapters, validation fixtures |
| Monorepo | `C:\Users\rynas\PyCharmMiscProject` | Photomatch; the plugin used to live at `mobile/app/tool/mutation/`. **Read only.** Never edit, commit or run builds there; monorepo follow-ups are listed for the owner (plan Phase 6) |

Code under `monorepo:mobile/app/tool/mutation/` matches this repo (only extraction edits and line endings differ),
so nothing needs to be pulled over as code. What is missing lives elsewhere in the monorepo:

| Need | Monorepo source |
|---|---|
| ADRs → `docs/adr/0001`-`0007` | `docs/adr/0027`, `0029`-`0034` (skip 0028) |
| `docs/known-issues.md` | `mobile/app/docs/conductor_tracks/mutation-controller-findings.md` (open entries only) |
| CI | `.github/workflows/mutation-testui.yml`; IDE-tests track Phase 4 in `mobile/app/docs/conductor_tracks/mutation-controller/mobile_mutationidetests_20261210/plan.md` |
| Agents | `.claude/agents/{mutation-expert,mutation-plugin-reviewer,jetbrains-ux-expert}.md` |
| Skill | `mobile/app/.claude/skills/new-mutation-adapter/{SKILL.md,track-template.md}` |
| `CLAUDE.md` reviewer rule | `mobile/app/CLAUDE.md`, lines 221-224 |
| Conductor charter (to trim) | `conductor/workflow.md` |
| Release track Phases 5-7 | `mobile/app/docs/conductor_tracks/mutation-controller/mobile_mutationrelease_20261122/` (`plan.md` from line 127, `spec.md`, `wayfinder/map.md`) |

The owner's rule for all of it: **read first, then recreate only what holds for this repo. No copy-paste.** Drop
Photomatch, `mobile/app`, Flutter-app rules and the monorepo's conductor tooling (`tools.conductor_*`, orchestrated flow).

## ADR mapping (Decision 2)

0027 → 0001, 0029 → 0002, 0030 → 0003, 0031 → 0004, 0032 → 0005, 0033 → 0006, 0034 → 0007. About 90 `ADR 00xx`
references in code and docs must be rewritten in the same task (`git grep -n "ADR 00[23][0-9]"`). Each new ADR gets
"Recorded in the Photomatch monorepo as ADR 00xx; carried over 2026-12-22."

## Traps

- **Tests that read docs:** `AdapterAuthoringGuideTest` needs every contract token (capability, event type,
  descriptor property, `MUTATION_*` variable, argv variable, adapter command) backticked in
  `docs/adapter-authoring.md`; `RunSettingsTest` needs `**Nested**` in `CONTEXT.md`. Run both after doc edits:
  `./gradlew :core:test --tests '*AdapterAuthoringGuideTest' --tests '*RunSettingsTest'`.
- **`HardCodedScanTest`** (ui) scans sources for paths and literals and has an allow-list that includes
  `mobile/app`, `run.sh`, `HISTORY.md`. Deleting the legacy scripts or renaming paths can break it; keep the
  banned-string entries, they are a guard.
- **Monorepo-prefixed test data** (`DiffRunTest`, `ChangedLinesTest`, `HeadlessRunTest`, `ConfigLoaderTest`,
  `ConfigOverviewTest`, `shards_test.dart`, `spec-example.json`) uses `mobile/app` on purpose to test path
  prefixes. Leave it.
- **Shell:** Windows 11. Bash tool is Git Bash; the owner prefers PowerShell syntax in suggestions. `validationTest`
  needs `VALIDATE_BASH` set to Git Bash.
- **Gradle runs** take minutes; `./gradlew test` is the full fast tier. `adapterContractTest`, `testUi` and
  `validationTest` need real tools or a downloaded IDE and are not part of `test`.

## Rules for this repo

- Commits only on the feature branch; never push to `main`, never force-push. Every commit body carries the task
  record (what changed, why, what was verified) and ends with `AI-Assisted: Claude`.
- Tick a task in `plan.md` only when its `Tests:` line holds; record any answer the owner gives mid-task in spec.md
  § Clarifications before writing more code.
- Ask before adding a dependency (Phase 5 CI uses only GitHub-hosted actions already used by the monorepo workflow:
  `actions/checkout@v4`, `setup-java@v4`, `gradle/actions/setup-gradle@v4`, `setup-node@v4`, `cache@v4`,
  `upload-artifact@v4`).
- The owner wants terse answers in bullets, no preamble.

## Next step

Ask the owner whether to start Phase 4 (design record, known issues, process files: ADRs 0001-0007,
`docs/known-issues.md`, `IDEAS.md` references, conductor charter, root `CLAUDE.md`, agents and skill, monorepo wording).
