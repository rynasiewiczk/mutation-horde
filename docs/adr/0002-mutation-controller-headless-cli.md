---
status: accepted
---

# Mutation controller: a headless front-end and the core boundary

## Context

ADR 0001 makes the mutation controller one piece of code under two hosts: the IntelliJ plugin and a command-line
front-end for CI. A pipeline needs to run the controller and fail a build on its score, as Stryker
(`thresholds.break`) and Infection (`--min-msi`) do.

Keeping `com.intellij` imports out of the controller packages is not enough for a headless build. A compile
classpath that includes the IntelliJ Platform would still let a headless module reach IntelliJ types through a
transitive import. The boundary has to be drawn at file level and enforced by the build, not by a text scan.

## Decision

- **Two front-ends over one controller.** The IntelliJ plugin and the CLI call the same controller code and
  neither depends on the other. Adapters, the protocol and the report format are the same for both (ADR 0001).
- **Three Gradle projects at the repository root:**
  - `core`: a plain Kotlin/JVM library with no IntelliJ Platform Gradle plugin. It holds the controller,
    configuration, discovery, history, protocol, report, run, wizard (except `wizard/ui/`) and every piece of UI
    logic whose closure is IntelliJ-free (presentation models, rerun planning, run settings, sorting, labels).
  - `cli`: a Gradle `application` project that depends on `core` only. It produces the `mutation-controller`
    launcher.
  - `ui`: the IntelliJ plugin. It depends on `core` and keeps only drawing and IntelliJ glue.
- **What goes where.** A class belongs in `core` when its transitive closure is IntelliJ-free: no `com.intellij`,
  `javax.swing` or `java.awt` reference, and no same-package reference to a type that stays in `ui`. The package
  name does not change when a file moves. A test that reaches both is split: the part that needs only core types
  lives in `core`, the rest stays in `ui`. Five `config/` files are IntelliJ-bound and stay in `ui`:
  `LocalOverridesIo.kt`, `ConfigNavigation.kt`, `ConfigOverviewConfigurable.kt`, `ConfigOverviewView.kt`,
  `ConfigSchemaProviderFactory.kt`.
- **One run preparation for both front-ends.** `controller/RunPreparation` turns a request into the run's inputs:
  the fingerprint (`audit` included), which files to protect, whether the run stores closures, and `BadTarget` for
  a non-path target the adapter does not accept. `controller/MutantRerun` judges a one-mutant rerun; rerun planning
  is `console/RerunSelection` behind `RerunPlan` and `SurvivorRun`; the committed/local config split is
  `config/ConfigLayers`; the settings page's run-defaults editing is `config/RunDefaultsForm`. A capability's wire
  name is `Capability.wireName`, read from its `@JsonProperty`.
- **Enforcement.** The build first: `cli` cannot compile against IntelliJ because it is not on its classpath, and
  `core` declares no IntelliJ dependency. `HeadlessBoundaryTest` second: it asserts that `cli` depends on `core`
  only, that no file under `core/` or `cli/` imports `com.intellij`, and it pins the `config/` allow-list, so a new
  file there must be classified before it lands.
- **Allowed dependencies.** `core` and `cli` use the Kotlin standard library, the JDK, Jackson and the JSON-schema
  validator. The CLI parses its arguments by hand. Any further library needs the owner's approval first.
- **Exit codes.** Each condition has its own code. When several apply, the first in this list wins:

  | Code | Meaning |
  |---|---|
  | 64 | usage error (bad arguments, unknown workspace or target) |
  | 1 | crash or unexpected error |
  | 3 | no score (no mutant scored) |
  | 4 | incomplete run (no `runFinished`, or partial) |
  | 2 | score below `--break`, or a diff run (`--since`) with more undetected mutants on the changed lines than `--max-survivors` |
  | 5 | regression against a baseline (ratchet) |
  | 6 | no baseline to compare against |

  Exit 0 means the threshold was met and nothing else failed. Code 2 serves both gates because a run is either
  full or diff: `--break` with `--since`, and `--max-survivors` without `--since`, are usage errors (64). What
  makes a run partial and a baseline comparable is ADR 0004.
- **Trust.** The IDE gates config commands behind project trust (ADR 0001). The CLI has no such prompt: it runs in
  the job that already builds the repository, treats the workspace it is pointed at as trusted, and never runs a
  config command outside that workspace.

## Considered

- **A fat jar instead of a `core` project:** rejected. The plugin and the CLI would each carry a copy of the core,
  and the boundary would be a convention rather than a dependency edge.
- **A text scan for IntelliJ imports:** kept only as the second check; it cannot see transitive reach.
- **A pinned per-file list of everything in `core`:** rejected; only the `config/` allow-list is pinned, the rest is
  guarded by the build.

## Consequences

- The boundary is a dependency edge the compiler checks. Adding an IntelliJ reference to a `core` file fails the
  build.
- `ui` shrinks to rendering and platform glue; every new class whose closure is IntelliJ-free goes to `core` and
  gets a plain unit test.
- The CLI's exit codes are a public contract for CI pipelines. Changing a code or the precedence order is a
  breaking change and needs a new ADR.
