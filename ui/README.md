# Mutation Horde plugin

The IntelliJ front-end of the mutation testing controller (id `pl.rynasiewicz.mutationtestrunner`). It runs
the controller in `../core` through the bundled adapters and shows the results in the **Mutation Explorer** tool
window. Distributed as a zip for *Install Plugin from Disk*. Terms are those of [`../CONTEXT.md`](../CONTEXT.md).

## Requirements

- Any JetBrains IDE on platform 253 (2025.3) or newer, Android Studio included. The build compiles against
  IntelliJ IDEA 2025.3 (`integrationIdeVersion` in `build.gradle.kts`), downloaded by Gradle, with a Java 21 toolchain.
- The mutation tool of each workspace (dart_mutant, PIT via Gradle or Maven, Stryker.NET, StrykerJS). The
  Configuration wizard's Prerequisite guide and **Check Setup** say what is missing and how to install it.

## Build

From the repository root:

```bash
./gradlew :ui:test           # unit and platform tests of the plugin
./gradlew :ui:buildPlugin    # zip in ui/build/distributions/
./gradlew :ui:runIde         # sandbox IDE with the plugin installed
./gradlew :ui:testUi         # real IDE driven by Starter + Driver (src/testUi); not part of test or check
./gradlew :ui:adapterContractTest   # protocol contract suite against the real tools
```

Gradle finds an installed JDK 21 itself; no machine path is configured.

## Install

1. *Settings > Plugins >* gear icon *> Install Plugin from Disk...*
2. Pick `ui/build/distributions/<name>-<version>.zip`.
3. Restart the IDE.

## Set up a project

*Tools > Set Up Mutation Testing...* (or the Explorer's first-run link) opens the Configuration wizard. It detects
workspaces and their adapter, lists every prerequisite (Prerequisite guide), and writes:

- `.mutation-controller.json`: the Committed config, only values that differ from the defaults, no machine paths.
- `.mutation-controller.local.json`: the Local overrides, gitignored (`jobs`, machine paths, timeout and sample).
- `.mutation/adapters/<adapter>/`: the extracted adapter.

A re-run of the wizard is non-destructive: it keeps every override it does not set itself. Nothing the config
supplies runs before the project is trusted (Execution policy).

## Use

- **Mutation Explorer** (right side): the workspaces' targets with their last score, Outdated (`~`) and
  Needs attention markers, a Survivors pane and, when shown, the Related tests section.
- Run actions: **Run Mutation Testing**, **Run Outdated**, **Run Survivors**, **Run on Changes Since…** (Diff run),
  **Audit Ignores**, **Re-run this mutant**. Each run also exists as a run configuration ("Mutate <target>").
- On a survivor: **Jump to Source**, **Show Diff**, **Ignore…** (inserts the adapter's inline marker), **Copy as Prompt**.
- **Dismiss 'Outdated: tests changed'** hides a tests-changed badge; **Restore Dismissed Badges** (gear menu) undoes it.
- **Check Setup** runs the adapter's prerequisite probes. An adapter Setup problem shows a red banner per workspace
  and blocks runs until **Re-check** passes or a run finishes.
- The project view shows each file's or folder's last score.
- *Tools > Open Mutation Report...* shows a report file as a run in the Run window; in its test tree,
  **Open Test** opens the test that killed or covered a mutant.

## Settings

- *Settings > Tools > Mutation Settings*: the merged config per workspace with each value's source. Only a
  workspace's timeout, jobs and sample are editable, and they go to the Local overrides, never the Committed config.
- *Mutation Settings > Explorer*: **Show related tests** (global, off by default, applies after the project is reopened).

## Troubleshooting

| Symptom | Fix |
|---|---|
| Explorer asks to trust the project | Nothing from the config runs in an untrusted project; use **Trust Project**. |
| "Targets could not be listed" | **Show Output** for the adapter's error, then **Check Setup**. |
| A red setup banner on a workspace | Open the details, run the fix command it names, then **Re-check**. |
| "needs a newer plugin version" | The config or adapter protocol is newer than this plugin; update it. |
| Build fails resolving a Java 21 toolchain | Install a JDK 21 (e.g. Eclipse Temurin) where Gradle auto-detects it. |
| A dart_mutant run leaves files modified | dart_mutant mutates in place; a killed IDE can strand a mutant. `git diff` and restore it. |
