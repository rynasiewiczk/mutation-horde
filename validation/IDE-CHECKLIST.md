# IDE checklist for the validation fixtures

Features `validate.sh` cannot drive because they live in the IntelliJ plugin. Walk it once before the track's final
checkpoint, in a sandbox IDE (`./gradlew :ui:runIde` in `tool/mutation`), opening each fixture root as its own
project: `validation/dart`, `validation/jvm`, `validation/dotnet`. Words are those of `../CONTEXT.md`.
Mark each line `[x]` with the date and IDE build, or write what you saw instead.

Fixture names below are scenario ids from `catalogue.json`; each scenario's intent says which unit it uses.

## Configuration wizard and Prerequisite guide

- [ ] **Dart root, wizard.** Open `validation/dart`, run the Configuration wizard. Expect the files it proposes to match the
  committed `.mutation-controller.json` and `mutation-ignore.json` (no diff on Finish). Scenario: every Dart scenario depends on it.
- [ ] **Prerequisite guide, all found.** With dart and flutter installed, the step lists each prerequisite with a status such as
  "Installed <version>" and the footer reads "All prerequisites found". Next and Finish stay enabled.
- [ ] **Prerequisite guide, one missing.** Hide a tool (rename it on PATH), click Re-check. Expect its row to read "Not found" with
  Open docs and Copy command; the guide warns but Next and Finish are not blocked. Repeat on `validation/jvm` (mvn, JDK 21) and
  `validation/dotnet` (SDK 8).

## Explorer

- [ ] **Jump to Source.** Dart `known-survivor`: run `lib/discount.dart`, open a surviving mutant, choose Jump to Source. Expect the
  editor at that mutant's line (the untested `Discount` boundary).
- [ ] **Not reached by the selected tests.** Dart `not-reached`: the `legacyFormat` mutants read "Not reached by the selected tests",
  with a different icon from "No related tests found".
- [ ] **Per-test view.** Dart `per-test-view`: open the Per-test view on `lib/discount.dart`. Expect each test file with the mutants it
  killed and the ones it covered but never killed; a test file that killed nothing still appears. On `validation/jvm` (PIT records
  the first killing test only) expect fewer kills per test and no empty list for the tests that killed something.
- [ ] **Re-run this mutant.** Dart `known-survivor`: on a Survived mutant choose Re-run this mutant. Expect its new status and the
  score unchanged until the next full run; with the editor holding an unsaved buffer of that file the action is refused. The action
  is absent on a Not reached mutant and on a CompileError mutant (`validation/dotnet`, `compile-error`, unit `Codes`).
- [ ] **Outdated and Dismiss 'Outdated: tests changed'.** Run `lib/pricing.dart`, edit `test/pricing_test.dart` (add a blank line, save).
  Expect `pricing.dart` Outdated with a `~` score prefix and the "tests changed" badge. Choose Dismiss 'Outdated: tests changed'
  on it: the target reads as fresh; edit the test again and the badge returns. Gear menu, Restore Dismissed Badges, clears every
  dismissal.
- [ ] **Needs attention.** With the Outdated target above plus a never-run target, turn on Needs attention. Expect only the targets
  that are not run, Outdated or without related tests; the dismissed target drops out.

## Audit run

- [ ] **Audit Ignores.** Dart `ignore-rule-equivalent` and `stale-ignore`: start an Audit run. Expect the ignores still needed to
  be reported as such and the rule that matches no mutant to be named as a Stale ignore. On `validation/dotnet`
  (`stryker-disable-comment`) the Stryker comment ignore is counted as not audited, never reported as still needed.
  There is no headless Audit flag (`../IDEAS.md`), so this is the only check.

## Cancelled and timed-out runs

- [ ] **Cancel a Stryker.NET run.** `validation/dotnet`, run `src/Shop/Pricing.cs`, cancel after a few seconds. Expect the Explorer to
  show no partial results for the target and its previous score unchanged.
- [ ] **No orphan process.** After that cancel, and after a `timeouts-run` on `validation/dotnet`, check that no `testhost`,
  `MSBuild` or `VBCSCompiler` process is left (Task Manager or `Get-Process testhost,MSBuild,VBCSCompiler`). Any left over is a bug to file.
