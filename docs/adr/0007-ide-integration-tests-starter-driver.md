---
status: accepted
---

# IDE integration tests with Starter + Driver

## Context

The plugin (ADR 0001) has unit tests (`core`) and headless platform tests (`ui`, `BasePlatformTestCase`). Neither
starts a real IDE with the built zip, so plugin packaging, the extracted adapter and a real tool process are never
tested together. Wizard layout, related-test and tree-row defects have been found only in a real IDE or by the CLI
oracle.

## Options

| Option | Verdict |
|---|---|
| Starter + Driver (`com.jetbrains.intellij.tools:ide-starter-*`, `driver-*`) | **Chosen.** JetBrains' framework for new UI and integration tests; installs the plugin zip into a real IDE on a test project and drives it. Driver is experimental: pin versions. |
| Remote Robot (`intellij-ui-test-robot`) | Rejected: JetBrains has no further plans for it. |
| Platform tests only | Kept for logic and state; cannot cover the packaged zip, a real adapter process, cancel of a process tree or an IDE restart. |
| IDE MCP server driven by an agent | Not a test tier: interactive, not reproducible, cannot reach the Explorer's actions (not registered in `plugin.xml`). |
| CLI session script (`validation/cli_session.sh`) | Kept as the contract-level smoke, no IDE. |

Test pyramid: unit (`core`) -> platform tests (`ui`) -> **IDE integration tests (Starter + Driver, own fixtures,
CI)** -> CLI oracles on pinned third-party projects (developer-run) -> human dogfooding sessions (judgment).

## Decision

**The IntelliJ Platform Gradle Plugin's `testUi` suite (2.20.x), source set `src/testUi` and task `testUi`, in
`ui/`**, starts IntelliJ IDEA (2025.3, the plugin's `sinceBuild` 253, unless a newer release is selected) with the
zip from `buildPlugin` installed, on a fixture copy in a fresh temp directory whose path holds a space.

- **Versions pinned in one place** (`ui/build.gradle.kts`); a Starter/Driver version bump is its own commit.
- **Gradle scoping.** Starter, Driver and JUnit come with the plugin's `testUi` suite and sit on its configurations
  only. The task depends on `buildPlugin`; the plugin sets the zip path (`path.to.build.plugin`) and the IDE version
  (`ide.test.version`). The build checks the `test` and `adapterContractTest` classpaths for Starter artifacts
  before either runs; neither contains an `ide-starter` artifact, and `test` runs no integration test.
- **State and triggers.** Assert on disk state from the test JVM by default: `.mutation-controller.json`, the
  history entry beside each stored report (`HISTORY.md` for dart_mutant), stored report JSON, source markers.
  Find UI components by stable accessible names; where a scenario still finds a control by dialog title, visible
  button text or panel class, a UI wording change breaks it until it moves to an accessible name. Clicks go through
  Swing on the EDT (`AbstractButton.doClick`, `ActionButton.click`), never a screen-coordinate mouse click, because
  the test IDE's window is not guaranteed to be in front. Only if a state cannot be read from disk, add a read-only
  project service returning the last published `ExplorerSession` summary. Logic stays in `core`.
- **Fixtures** are separate copies under `ui/src/testUi/fixtures/` (outside `resources/`, so not on a classpath; a
  copy skips `node_modules`, reports, `HISTORY.md` and local config), pinned exactly, lockfile committed, installed
  with `npm ci`.
- **Budget:** under 20 minutes for the `testUi` step of each CI job, the step's time limit, so an overrun fails the
  job. Unsharded, the whole suite took about 28 minutes on Windows and 24 on Linux in CI (2026-12-22), and a slow
  Windows runner took 47 for the job. With five shards and warm caches (run 51433626277, 2026-12-23) a step took
  6.5-9.3 minutes on Linux, 9.9-13.7 on Windows with IDEA 2025.3 and 12.9-15.8 on Windows with IDEA 2026.3.2; the
  owner raised the budget from 15 to 20 rather than add a sixth shard (four more jobs). CI runs the suite in shards: `-PtestUiShard=<n>` runs the scenario classes listed for shard n in
  `ui/src/testUi/shards.properties`, every test class in exactly one shard (the `testUi` task checks it), one CI job
  per shard. A scenario that pushes a shard over the budget moves to another shard or a new one.

**Product split:**

- **CI:** IntelliJ IDEA 2025.3 and the newest release (the newest IU the Plugin Verifier job checks) on Windows and
  Linux, the release a Gradle property (`-PtestUiIdeVersion`); the plugin is built against 2025.3 either way. IDEA
  runs the plugin on the free tier. Android Studio too once a release on platform build >= 253 is confirmed.
- **Local only** (`-PintegrationIde=WS|RD`, never selected in CI): the smoke scenario on WebStorm or Rider (Starter drives
  both, shown 2026-12-23), with the developer's own licence: `MUTATION_IT_LICENSE` names the licence key file, which the test copies into the test IDE's config
  directory; `-PintegrationIdePath` uses an installed IDE instead of a download. Without a licence the
  `checkIntegrationIde` task fails, naming it, before any scenario starts. A licence key is a secret: never in code,
  the repository or logs. In CI the Plugin Verifier covers WebStorm (newest) on every pull request; it does not start
  an IDE.

## Consequences

- Experimental Driver API: one wrapper class per UI area, so a break stays local.
- Timing: wait on state transitions with timeouts, never fixed sleeps.
- The PR workflow runs `testUi` in one job per OS (Windows, Linux), IDEA release and shard; IDE downloads are cached
  per OS and release.
