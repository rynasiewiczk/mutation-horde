# Known issues

Open gaps in the controller that adapter authors and users may hit. Each entry has a stable id; refer to it by
that id in commits, issues and ADRs. Open a new gap as a GitHub issue, or add it here in the same format if it
needs the evidence kept next to the code. When an entry is fixed, remove it in the fixing commit and name its
id in the commit message.

Paths are relative to the repository root. Line numbers were checked on 2026-12-22 and drift as the code moves;
the named symbol is the stable reference. Terms follow [`CONTEXT.md`](../CONTEXT.md).

Entry format: **Symptom**, **Evidence**, **Impact**, **Suggested fix**.

## KI-1: `listTargets` is never contract-checked

- **Symptom:** the per-adapter contract tests never run an adapter's `listTargets` command, so a malformed target
  list still passes `adapterContractTest`.
- **Evidence:** the config-driven driver returns nothing for it,
  `ui/src/test/kotlin/pl/rynasiewicz/mutationtesting/adapters/ConfigDriver.kt:66`
  (`override fun listTargets(): String? = null`). `ContractSuite.check` validates the output only when the
  driver returns some (`core/src/main/kotlin/pl/rynasiewicz/mutationtesting/protocol/ContractSuite.kt:54`,
  `checkTargets` at line 70).
- **Impact:** the `LIST_TARGETS_SHAPE` rule never fires for a real adapter, although test selection, learned
  discovery and Reused results all read this output.
- **Suggested fix:** make `ConfigDriver.listTargets()` run `adapter.listTargets` the way `describe()` does
  (stdout only, exit code checked).

## KI-2: Stryker.NET's `describe` id differs from its adapter folder

- **Symptom:** the Stryker.NET adapter reports the id `stryker-net`; its folder under `adapters/` and its
  Adapter descriptor's `adapter` field are `stryker_net`.
- **Evidence:**
  - `adapters/stryker_net/src/StrykerNetAdapter/Describe.cs:13` (`AdapterId = "stryker-net"`), asserted in
    `adapters/stryker_net/tests/StrykerNetAdapter.Tests/DescribeTests.cs:16`.
  - `core/src/main/resources/adapters/stryker-net.json:6` (`"adapter": "stryker_net"`), asserted in
    `core/src/test/kotlin/pl/rynasiewicz/mutationtesting/wizard/StrykerNetDescriptorTest.kt:38`.
  - The descriptor schema says the two are equal
    (`core/src/main/resources/schema/adapter-descriptor.schema.json:25`), but no test compares a bundled
    descriptor's `adapter` with the id its adapter's `describe` prints.
  - The controller keys adapter files by the `describe` id: `Fingerprint.adapterFiles`
    (`core/src/main/kotlin/pl/rynasiewicz/mutationtesting/controller/Fingerprint.kt:80-86`) reads the stamp at
    `AdapterStamp.path(workspaceRoot, <describe id>)` (`controller/AdapterStamp.kt:26-27`), that is
    `.mutation/adapters/stryker-net/.adapter-version`, which is never written; `AdapterDescriptors.buildOutput`
    (`wizard/AdapterDescriptor.kt:285-286`) finds no descriptor for `stryker-net`.
  - `historyContext` (`controller/MutationRunController.kt:305-309`) places `${historyDir}` under
    `.mutation/history/<describe id>/` (`controller/ToolHistoryDir.kt:38`).
- **Impact:** a hand edit of the extracted Stryker.NET adapter files never changes the run fingerprint, so
  results are not marked Outdated. `${historyDir}` would land under a folder named after the `describe` id;
  latent today, because the Stryker.NET descriptor does not use `${historyDir}`.
- **Suggested fix:** change the adapter's id to `stryker_net` (a fingerprint change, so existing results go
  Outdated once), and add a check, for example in the contract test, that every bundled descriptor's `adapter`
  equals the id its `describe` prints.

## KI-3: Stale `mutatorSelection` text in the descriptor schema

- **Symptom:** the schema's description of `mutatorSelection` lists Stryker.NET under `generation`.
- **Evidence:** `core/src/main/resources/schema/adapter-descriptor.schema.json:50` ("generation: ... (PIT,
  Stryker.NET)"), while `core/src/main/resources/adapters/stryker-net.json:7` declares `pre-test-filter`, which
  `core/src/test/kotlin/pl/rynasiewicz/mutationtesting/wizard/MutatorSelectionModeTest.kt` asserts.
- **Impact:** an adapter author reading the schema copies the wrong mode. Text only.
- **Suggested fix:** move Stryker.NET to the `pre-test-filter` sentence.

## KI-4: The Nested choice never reaches an adapter

- **Symptom:** an adapter can declare the `nested` capability, and the run configuration then shows the Nested
  field, but the choice is not passed to the adapter.
- **Evidence:** `nested` gates only the run-configuration field
  (`core/src/main/kotlin/pl/rynasiewicz/mutationtesting/runconfig/RunConfigCheck.kt:27`); the value is stored as
  `defaults.nested` (`runconfig/RunSettings.kt:72`). `Variables.KNOWN` (`config/Variables.kt:69-72`) has no
  variable for it, and `CommandRunner` (`controller/CommandRunner.kt:468-474`) sets no environment variable for
  it (`MUTATION_NESTED_ROOTS` there is about nested workspace roots, not this choice).
- **Impact:** an adapter that declares `nested` silently ignores the user's choice. dart_mutant parses
  `--no-recursive` (`adapters/dart_mutant/lib/src/options.dart:90`), but the controller never passes it, so it is
  reachable only by adding the flag to the workspace's `run` argv by hand.
- **Suggested fix:** either add a `${nested}` variable (or environment variable) gated by the capability, or
  remove the capability and the field.

## KI-5: `ConfigDriver` supports only file events

- **Symptom:** the config-driven contract driver refuses an adapter whose `events` is `stdout`.
- **Evidence:** `ui/src/test/kotlin/pl/rynasiewicz/mutationtesting/adapters/ConfigDriver.kt:80`
  (`check(adapter.events == EventChannel.FILE)`).
- **Impact:** a new adapter that writes Live events as prefixed stdout lines needs its own driver for the
  contract test.
- **Suggested fix:** when `events` is `stdout`, read stdout lines with the configured `eventPrefix`.

## KI-6: Capabilities are static per descriptor

- **Symptom:** an adapter cannot declare a capability for some configurations only. A descriptor's
  `capabilities` list holds for every run of the workspace.
- **Evidence:** the StrykerJS adapter honours the controller's test selection under `vitest` only
  (`adapters/strykerjs/src/config.mjs:144`), so its descriptors
  (`core/src/main/resources/adapters/strykerjs-js.json`, `strykerjs-ts.json`) leave `testSelection` out;
  `adapters/strykerjs/README.md` ("Not claimed") records why. The descriptor loader reads the list as fixed
  (`core/src/main/kotlin/pl/rynasiewicz/mutationtesting/wizard/AdapterDescriptor.kt:298-299`).
- **Impact:** test selection (the run configuration's tests field, gated in
  `core/src/main/kotlin/pl/rynasiewicz/mutationtesting/runconfig/RunConfigCheck.kt:28`) is unavailable for
  every StrykerJS workspace, including vitest ones where the adapter would honour it. Claiming it for every runner instead would be unverified for jest and mocha.
- **Suggested fix:** let a capability declaration depend on a config value the adapter reads per run, or let
  `describe` report capabilities per run. Either is a generic, adapter-neutral extension and needs an update
  to [ADR 0001](adr/0001-mutation-testing-controller.md).

## KI-7: The wizard runs an adapter's `verifySetup` without showing it first

- **Symptom:** after Finish, the Configuration wizard runs each descriptor's `verifySetup` commands in the user's
  workspace (in a trusted project only), with no preview or confirmation.
- **Evidence:** `core/src/main/kotlin/pl/rynasiewicz/mutationtesting/wizard/PostFinishCheck.kt:66`
  (`descriptor?.verifySetup(root, os)`), run by `WizardVerification.verify` (`wizard/WizardVerification.kt:59`).
  The StrykerJS descriptors run `pnpm install`, `yarn install` or `npm install --no-audit --no-fund`, picked by
  lockfile (`core/src/main/resources/adapters/strykerjs-js.json:110-153`); each needs the network, runs
  install scripts and can rewrite the lockfile. The schema's `verifySetup`
  (`core/src/main/resources/schema/adapter-descriptor.schema.json:77`) has no field to declare such side effects.
- **Impact:** a setup step with network and file side effects runs on the user's project with no prior notice;
  the user learns what ran only from the result. Choosing the command by lockfile reduces the risk but does not
  remove it.
- **Suggested fix:** show the `verifySetup` commands in the wizard before they run and let the user confirm, and
  give the descriptor schema a field (for example `sideEffects` or `network`) so the wizard can say what a
  command will touch.
