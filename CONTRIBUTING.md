# Contributing to Mutation Horde

Project vocabulary is defined in [`CONTEXT.md`](CONTEXT.md); use those terms in code, UI text and commits.

## Build and test

Requires a JDK 21 (Gradle auto-detects it; no machine path is configured).

```bash
./gradlew test               # unit tests of core, cli and ui
./gradlew :ui:buildPlugin    # plugin zip in ui/build/distributions/
./gradlew :cli:installDist   # CLI launcher in cli/build/install/mutation-controller/bin/
```

- The Dart adapter's reuse tests need `dart pub get` in `adapters/dart_mutant` first; they skip with a
  message otherwise.
- Local builds get the version `<pluginVersion>-dev.<shortsha>`; a release passes its tag as `-PreleaseTag=vX.Y.Z`
  (`vX.Y.Z-beta.N` publishes to the `beta` channel).

To try a local build in an IDE: `./gradlew :ui:buildPlugin`, then *Settings > Plugins >* gear icon *> Install Plugin from Disk...* and pick the zip from `ui/build/distributions/`.

## Repository layout

| Path | What |
|---|---|
| `core/` | The headless controller: config, protocol, run preparation, history, reuse, staleness, wizard logic. No IntelliJ dependency. |
| `cli/` | `mutation-controller` launcher (`run`, `export-html`). Depends on `core` only. |
| `ui/` | The IntelliJ plugin: Mutation Explorer, Mutation Settings, Configuration wizard, run configurations. Depends on `core`. |
| `adapters/` | Reference adapters bundled into the plugin (`dart_mutant`, `pit`, `stryker_net`, `strykerjs`) and the shared contract cases (`contract/`). |
| `buildSrc/` | `AdapterBundle`: packs the adapters into the plugin's resources. |
| `validation/` | One fixture per adapter (Dart, Maven PIT, .NET) and a driver that checks controller behaviour against recorded oracles. |
| `docs/` | `adapter-authoring.md`, kept in step with the code by `AdapterAuthoringGuideTest`; the design record in `adr/`. |

The design decisions cited as "ADR 00xx" in code and docs are in [`docs/adr/`](docs/adr/):
[0001 controller](docs/adr/0001-mutation-testing-controller.md),
[0002 core/cli/ui split](docs/adr/0002-mutation-controller-headless-cli.md),
[0003 file-level reuse](docs/adr/0003-mutation-file-level-reuse.md),
[0004 partial runs and ratchet comparability](docs/adr/0004-mutation-partial-runs-and-ratchet-comparability.md),
[0005 contract compatibility](docs/adr/0005-mutation-contract-compatibility.md),
[0006 configVersion 2 marker description](docs/adr/0006-mutation-config-version-2-inline-marker-description.md),
[0007 IDE tests](docs/adr/0007-ide-integration-tests-starter-driver.md).

## Validation against the real tools

`validation/` holds one fixture per adapter (Dart, Maven PIT, .NET) and a driver that checks the controller's behaviour against
recorded oracles; see `validation/README.md`. Run it with `./gradlew validationTest` (`-PvalidationArgs="--adapter dart_mutant"`
to pick one; on Windows set `VALIDATE_BASH` to Git Bash). It is not part of `check` or `test` and takes minutes per adapter.

## IDE integration tests

`./gradlew :ui:testUi` starts a real IntelliJ IDEA (2025.3) with the zip from `buildPlugin` installed and drives it
with Starter + Driver (ADR 0007). Scenarios live in `ui/src/testUi/`, each on a fresh fixture copy in a temp
directory whose path holds a space. It is not part of `check` or `test`. The first run downloads the IDE (several GB, cached
in `out/` at the repository root, git-ignored). The IDE and Starter version is set once, in `ui/build.gradle.kts`
(`integrationIdeVersion`, shared with the compile target).

- `-PtestUiIdeVersion=<release>` starts another IntelliJ IDEA release (CI runs 2025.3 and the newest).
- `-PtestUiShard=<n>` runs only shard n of `ui/src/testUi/shards.properties`, as each CI job does. A new scenario class
  goes into exactly one shard; a sharded run fails otherwise.
- `-PintegrationIde=WS` (WebStorm) or `RD` (Rider) runs the smoke scenario on your own licensed IDE, locally only:
  set `MUTATION_IT_LICENSE` to the path of your licence key file, and add `-PintegrationIdePath=<install dir>` to use
  an installed IDE instead of a download. Without the licence `checkIntegrationIde` fails before any scenario starts.
  Never commit or print the key.

## Releasing

See [`RELEASING.md`](RELEASING.md).
