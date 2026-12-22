# IDE checklist for the validation fixtures

Features `validate.sh` cannot drive because they live in the IntelliJ plugin. Walk it once before the track's final
checkpoint, in a sandbox IDE (`./gradlew :ui:runIde` from the repository root), opening each fixture root as its own
project: `validation/dart`, `validation/jvm`, `validation/dotnet`. Words are those of `../CONTEXT.md`.
Mark each line `[x]` with the date and IDE build, or write what you saw instead. Undo any file you change with
`git checkout -- <file>` and delete files you add; a stray `.mutation-controller.local.json` in a fixture root is ignored by git but
read by the controller, so delete it after the wizard items.

Scenario ids are from `catalogue.json`; "ad hoc" means no scenario covers the item.

## Configuration wizard and Prerequisite guide

- [ ] **Wizard on each root** (scenario: all, ad hoc setup). Run the Configuration wizard on `validation/dart`, `validation/jvm` and
  `validation/dotnet`, and name the workspace `shop` (the wizard defaults to the folder name, and the committed files and every
  scenario use `shop`). Expect it to write `.mutation-controller.json` identical to the committed one (no git diff) and
  `.mutation-controller.local.json` equal to the fixture's `wizard-local.json`. It writes no `mutation-ignore.json`.
- [ ] **Prerequisite guide on `validation/dart`** (ad hoc). Rows: `dartMutant`, `flutter`, `adapterPubGet`. Before setup
  `adapterPubGet` reads "Created during setup"; "All prerequisites found" (above the table, not in a footer) shows only once every row
  is "Installed <version>" or created. Next and Finish are never blocked.
- [ ] **Prerequisite guide on `validation/jvm`** (ad hoc). Rows: `java` (need 21 or newer), `wrapper` (the `mvnw` file) and two
  build-file checks. Make `java` too old: the row reads "Too old (need ≥ 21)" with Open docs only (it has no install command, so no
  Copy command). Click Re-check after restoring.
- [ ] **Prerequisite guide on `validation/dotnet`** (ad hoc). The `dotnet` row offers Open docs only. Rename the SDK folder or hide it
  on PATH: "Not found"; Re-check after restoring.

## Explorer

- [ ] **Jump to Source** (`known-survivor`, unit `Discount`). Run `lib/discount.dart`, open a surviving mutant, choose Jump to Source:
  the editor opens at that mutant's line (the untested `Discount` boundary).
- [ ] **Not reached by the selected tests** (`not-reached`, unit `Pricing.legacyFormat`). The `legacyFormat` mutants read "Not reached by
  the selected tests". For the other word, add an empty `lib/orphan.dart` (ad hoc, delete afterwards): its target reads "No related
  tests found", with a different icon.
- [ ] **Per-test view, Dart** (`per-test-view`, units `Pricing`, `Discount`). Run the `lib` folder, open the Per-test view. Expect one
  row per test file ("<test>: kills N") with different counts for `pricing_test.dart` and `discount_test.dart`, and a "Killed no
  mutants (n)" group with the note "(coverage not reported by this tool)": dart_mutant never emits `coveredBy`, so covered-but-not-killed
  is not shown (a limit of the tool's report, not of the controller).
- [ ] **Per-test view, PIT** (`per-test-view`). On `validation/jvm` the view has no rows: the PIT listener writes no `testFiles`.
  A populated view would mean the gap was closed and this line should change.
- [ ] **Re-run this mutant** (`known-survivor`). On a Survived mutant of `Discount` choose Re-run this mutant: the mutant gets its new
  status and the shown score does not change until the next full run. With an unsaved edit in `lib/discount.dart` the action is refused
  with "… has unsaved changes; save it first". It is not offered on a Not reached row.
- [ ] **CompileError is not a Survivors row** (`compile-error`, unit `Codes`, `validation/dotnet`). After a run of `src/Shop/Codes.cs`
  the CompileError mutant is counted but does not appear in the Survivors list, so Re-run this mutant cannot be started on it.
- [ ] **Outdated and Dismiss 'Outdated: tests changed'** (ad hoc, on `lib/pricing.dart`). Run it, then edit `test/pricing_test.dart`
  (add a blank line, save). Expect Outdated with a `~` score prefix and the "tests changed" badge. Dismiss 'Outdated: tests changed':
  the target reads as fresh; edit the test again and the badge returns. Gear menu, Restore Dismissed Badges, undoes every dismissal.
- [ ] **Needs attention** (ad hoc). With the Outdated target above, the never-run `lib/orphan.dart` and a freshly run target, turn on
  Needs attention: only the not run, Outdated or without related tests targets stay; a dismissed target counts as up to date.

## Audit run

- [ ] **Audit Ignores, equivalent ignore** (`ignore-rule-equivalent`, unit `MathUtil`). Copy `ignore-variants/equivalent-abs.json`
  over `mutation-ignore.json` in `validation/dart`, run `lib/math_util.dart`, then start an Audit run. The Survivors line reads
  "Last audit: … · every ignore is still needed". Restore with `git checkout -- mutation-ignore.json`.
- [ ] **Stale ignore** (`stale-ignore`, unit `Constants`). Copy `ignore-variants/stale-constants.json` over `mutation-ignore.json`
  and run `lib/constants.dart`. A rule that matches no mutant is a run warning ("Stale ignore"), not an Audit result: look for it in
  the run's warnings. Restore the file.
- [ ] **No Audit on Stryker.NET** (`stryker-disable-comment`). On `validation/dotnet` the Audit Ignores action is not offered: the
  descriptor declares neither `audit` nor `ignores` (`stryker-net.json`). There is no headless Audit flag either: the CLI cannot start an Audit run.

## Cancelled and timed-out runs

- [ ] **Cancel a Stryker.NET run** (ad hoc, `validation/dotnet`). Run `src/Shop/Pricing.cs` and cancel after a few seconds. Expect no
  partial results for the target and its previous score unchanged. The Survivors title may read "Last full run: … · newer run
  incomplete"; either is acceptable, a partial score is not.
- [ ] **No new process left behind** (`timeouts-run`, `validation/dotnet`). Set `"timeouts": {"run": 5}` for workspace `shop` in
  `.mutation-controller.local.json` (what the scenario's overlay does), then:
  1. Record the baseline: `Get-CimInstance Win32_Process | ? { $_.Name -match 'testhost|vstest|MSBuild|dotnet' } | select ProcessId,CommandLine`.
  2. Run `src/Shop/Loops.cs` (unit `Loops.spin`) so the run times out, and repeat the cancel item once.
  3. List again. Any new `testhost`, `vstest.console`, or `dotnet` process whose command line holds `MSBuild.dll` is a bug to file.
  `VBCSCompiler` (the compiler server) outlives a build by design and is not one; `dotnet build-server shutdown` stops it.
