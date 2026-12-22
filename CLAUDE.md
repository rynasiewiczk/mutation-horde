# Mutation Horde

An IntelliJ Platform plugin (`ui/`), a headless controller (`core/`) and a CLI (`cli/`) that run mutation tools
through adapters (`adapters/`) and show or gate on their results. Overview: [`README.md`](README.md).

## Build and test

JDK 21; run from the repository root.

| Command | What it runs |
|---|---|
| `./gradlew test` | Unit tests of `core`, `cli` and `ui`: the fast tier, run before every commit |
| `./gradlew :ui:buildPlugin` | Plugin zip in `ui/build/distributions/` |
| `./gradlew :cli:installDist` | `mutation-controller` launcher in `cli/build/install/mutation-controller/bin/` |
| `./gradlew adapterContractTest` | Contract tests against real adapters (`core` and `ui`); needs the tools installed, skips with a message without them |
| `./gradlew :ui:testUi` | IDE integration tests (ADR 0007): a real IntelliJ IDEA with the built zip; downloads the IDE on first run. Never select `-PintegrationIde` in CI |
| `./gradlew validationTest` | Controller behaviour against recorded oracles on `validation/` fixtures; on Windows set `VALIDATE_BASH` to Git Bash |

Adapters have their own tests: `dart test` in `adapters/dart_mutant` (after `dart pub get`), `node --test` in
`adapters/strykerjs`, `dotnet test` in `adapters/stryker_net/tests`. Python under `validation/`:
`python -m unittest validation/test_check.py validation/test_gate.py validation/test_validate.py`.

`adapterContractTest`, `testUi` and `validationTest` are not part of `test`; run the one a change touches.

## Rules

- **Module boundary (ADR 0002).** No IntelliJ type in `core`: no `com.intellij`, `javax.swing` or `java.awt`
  reference. `cli` depends on `core` only. A `ui` file moves to `core` when its closure is IntelliJ-free. The build
  and `HeadlessBoundaryTest` guard it; never weaken either to make a change pass.
- **Glossary.** Use the terms in [`CONTEXT.md`](CONTEXT.md) in code, UI text, docs and commits. User-facing strings
  name things as `MutationTerms.kt` and `MutationBundle.properties` do. A new or changed term goes into
  `CONTEXT.md` in the same commit.
- **Adapter contract.** A change to a schema, the capability enum, the `MUTATION_*` variables, the argv variables,
  the event decoder, the rerun argv or the descriptor validation updates
  [`docs/adapter-authoring.md`](docs/adapter-authoring.md) in the same commit; `AdapterAuthoringGuideTest` checks it.
  A new adapter starts from the `new-mutation-adapter` skill and follows that guide.
- **Design record.** Decisions live in [`docs/adr/`](docs/adr/); open controller gaps in
  [`docs/known-issues.md`](docs/known-issues.md). A contract change updates the ADR it changes, which always states the current decision (no amendment log), or adds a new ADR.
- **No hard-coded tool knowledge in the controller.** Tool, language, shell and OS specifics belong in adapters and
  configuration (ADR 0001); `HardCodedScanTest` guards it. Keep its banned strings.
- **Process.** Work is planned as tracks under `docs/conductor_tracks/` in manual flow; the charter is
  [`docs/conductor_tracks/README.md`](docs/conductor_tracks/README.md).
- **Review.** Run the `mutation-plugin-reviewer` agent once per track on the whole track's diff after its last task
  (not per task), for any change under `ui/`, `adapters/` or `core/.../{console,runconfig,toolwindow}/`, and on any
  spec or plan for them. Act on its "Consults required" line (`mutation-expert`, `jetbrains-ux-expert`).
