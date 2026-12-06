# Marketplace readiness review: Mutation Test Runner

Date: 2026-11-28. Scope: `mobile/app/tool/mutation/` (core, cli, ui, adapters, docs) and the tracks listed in
`conductor/tracks.md`. Method: track and plan review, `./gradlew test` on the working tree, static scans of
`plugin.xml`, `build.gradle.kts`, source and docs. Not done: `verifyPlugin`, the adapter contract tier, a
manual IDE session. Statements below are marked **Verified** (I ran or read it) or **Inferred**.

## 1. Verdict

**Not ready to publish; ready to enter the release track.** The engine is mature: 7 roadmap tracks done, ~1,380
unit tests, three adapters, a documented contract (ADR 0027/0029-0032), and a 26-ticket decision record for the
release. What is missing is almost entirely the *release layer* (identity, packaging, CI, signing, listing, real-world
validation), which `mobile_mutationrelease_20261122` plans but has **0 of 54 tasks done**. Nothing found in this audit
contradicts that plan's design. Seven gaps below are not covered by any track.

Rough shape of the remaining work: Phase 1-2 (code and distribution) is the critical path; Phases 3-7 are mostly
process and owner actions. Calendar time is dominated by the dogfooding gate (Phase 3), not by coding.

## 2. State of the tracks (Verified from plan.md checkbox counts)

| Track | Open / done | Release relevance |
|---|---|---|
| `mutationcontroller` | 5 / 58 | Phase 8 (dogfood, extract, CI, docs, publish) moved to the release track. Close it. |
| `mutationrelease` | 54 / 0 | The release itself. Not started. |
| `mutationvalidation` | 7 / 27 | Phases 5-6 open (`validationTest` task, `IDE-CHECKLIST.md`, doc drift). Needed for the release gate. |
| `mutationparity` | 21 / 25 | PIT and Stryker.NET capability gaps (`MUTATION_RERUN`, ignores, audit). Ships users a visibly weaker PIT/.NET. |
| `mutationflakyparity`, `mutationreuseparity` | 17 / 0, 15 / 0 | Not started. Feature parity, not release blockers. |
| `mutationstrykerjs` | 27 / 0 | Landed (`adapters/strykerjs`). In 1.0 scope (owner decision 2026-12-05). |
| `mutation-controller-findings.md` | 7 open entries | See F-9. |

Registry hygiene: `conductor/tracks.md` lists `mobile_mutationdartfidelity` twice (lines ~308 and ~331).
`mutationcontroller` has 58 done and 5 open tasks that the release spec says "move"; the plan should be edited so the
audit tool stops reporting it as an open track.

## 3. Findings

Severity: **Blocker** = must be fixed before the first upload. **Major** = fix before 1.0 or ship with a documented
workaround. **Minor** = may follow 1.0. "When" is relative to the release track's phases.

### Blockers

**B1. Plugin identity in the shipped artifact is wrong (Verified).**
`plugin.xml` has `<name>Dart Mutation Testing</name>`, `<vendor>rynasiewicz</vendor>` with no `url`/`email`, a
one-line description, no `<change-notes>`, and the settings page is `displayName="Mutation Explorer"`. `ui/README.md`
still describes a Windows-only Git Bash tool installed from disk, with a settings table that no longer exists. The
Marketplace rejects/penalises incomplete vendor data and the name is permanent once approved.
*Fix:* release plan Phase 1 identity task plus Phase 6 listing task. Rewrite `ui/README.md` from scratch for the new
audience.
*When:* Phase 1 (name, vendor) and Phase 6 (description, notes). Name before any public artifact exists; it is
expensive to change afterwards.

**B2. No CI, no automated gates anywhere (Verified: no `.github/`, no workflow in repo).**
Nothing runs the unit tests, `verifyPlugin` or the contract matrix on push. The release spec's whole safety story
(Verifier on 2025.3 and newest, OS matrix, `NOT_DYNAMIC` fixture) is paper only.
*Fix:* Phase 5 as planned. Do the minimal PR workflow (`./gradlew test` + `verifyPlugin`) **early**, in Phase 1, rather
than at Phase 5, so Phases 1-4 are not developed without a safety net.
*When:* start of Phase 1; full gates before the first tag.

**B3. The unit-test suite is red on a clean run (Verified: `./gradlew test`, 1384 run, 2 failed, 1 skipped).**
- `AdapterAuthoringGuideTest`: `docs/adapter-authoring.md` does not mention `ignores` and `mutantRunMutatesInPlace`.
  A real doc-drift failure, caused by the parity track adding contract names without updating the guide.
- `PrerequisiteGuideTest."process runner kills the process tree on timeout"`: failed in extension-context close,
  `Failed to delete temp directory` on Windows, i.e. a child process still holds a file handle. Either the test
  leaks a process, or the **timeout does not fully kill the tree on Windows**; the second reading would be a product bug
  (see M3). Needs triage before it is dismissed as flaky.
Because `:core:test` failed, Gradle did not run `:ui:test` in that invocation, so **the platform-test results are
unknown** (re-run with `--continue`).
*Fix:* document the two names; reproduce the second failure in isolation, check for surviving child processes.
*When:* now. A release gate cannot be introduced on a red baseline.

**B4. No signing, release workflow or first-upload path exists (Inferred from plan: Phases 5 and 7 unchecked).**
Local builds still self-bump the version (`gradle.properties` is modified: 0.10.11 -> 0.10.13 by builds, and
`PluginVersion.bumpInFile` writes into the source tree on `buildPlugin`). The uncommitted diff shows this happening
now. A dirty tree after a build breaks reproducibility and is incompatible with a tag-derived version.
*Fix:* release plan Phase 1 version task, Phase 7 signing. Keep the "first upload by hand" step.
*When:* version scheme in Phase 1 (it touches every later phase); signing material before Phase 7, but create and
store the key early, because loss means rotation.

**B5. No real-world validation yet (release gate not started).**
Plan Phase 3 requires dogfooding PIT, dart_mutant and Stryker.NET with a friction log. The friction log table in the
spec is empty. Unit and fixture tests prove the contract, not that a stranger's project works. History: ~627 commits,
last 2026-11-24; the only user so far is the author on one Dart app.
*Fix:* Phase 3 as written, with Stryker.NET in Rider on a third-party OSS library. Add one **non-author** tester per
adapter if at all possible; author dogfooding systematically misses setup friction.
*When:* after Phases 1-2 (needs the public layout), before extraction. This is the longest elapsed phase; schedule
it first among the owner-driven items.

### Major

**M1. PIT listener delivery writes into `~/.m2` (Verified from memory/index and spec decision 9).**
Current design depends on a listener jar published to `mavenLocal`. The planned Gradle `-I` init script and Maven
`maven.repo.local.tail` route (Phase 2) removes that. Until then a user without the jar cannot run PIT at all, and
deleting it breaks existing projects (see project memory note). This is the most likely cause of failed first runs
for Java users.
*Fix:* Phase 2 as planned, plus the fresh-clone test with an empty `~/.m2`. Keep Maven >= 3.9 as a checked
precondition with a readable message.
*When:* Phase 2, before dogfooding PIT.

**M2. Windows-centric behaviour is the only tested one (Inferred).**
The author's machine is Windows 11. The CI matrix (Windows, macOS, Linux) is planned but nothing proves path
separators, `.cmd`/`.bat` executable resolution, `bash` assumptions in `run.sh`/`measure_folder.sh`, or case
sensitivity on Linux/macOS. `cli/` and several top-level scripts (`run.sh`, `tree.dart`, `compare_runs.py`)
suggest Dart and Bash dependence remains outside the plugin proper.
*Fix:* OS matrix in the PR workflow; audit `spikes/` and loose scripts as Phase 4 plans. Ship nothing in the plugin
zip that needs Git Bash.
*When:* matrix in Phase 5, but run it once manually on Linux/macOS during Phase 3.

**M3. Process lifecycle on cancel/timeout (Verified code path, behaviour Inferred).**
`CommandRunner`, `GitChangedLines`, `InstallRunner` and `PrerequisiteCheck` use raw `ProcessBuilder`, not the
platform's `GeneralCommandLine`/`OSProcessHandler`/`KillableProcessHandler`. The platform handlers provide
tree-kill, encoding handling and consistent cancellation; hand-rolled kill logic is where B3's second failure
points. The notes also record that a killed IDE can strand a mutated source file (in-place mutation, dart_mutant).
That is a **data-safety** risk for a tool that edits user files.
*Fix:* (a) verify tree-kill on all three OSs with a spawn-grandchild test; (b) on startup and on cancel, detect and
restore stranded mutants (adapter `cleanup` exists; check it is invoked on abnormal exit); (c) warn in the listing and
docs that in-place adapters require a clean VCS state. Moving `core` to platform process APIs is optional and
costs the IDE-independence of `core`/`cli`; recommend keeping `core` pure and wrapping only at the UI seam.
*When:* (a) and (b) before 1.0; (c) at Phase 6.

**M4. Threading and read/write-action discipline is unverified (Verified counts, review Inferred).**
Only 6 of 60 UI files reference read actions or background tasks, and one `invokeAndWait` in `EditorSeams.kt`.
That is plausible for a plugin that mostly pushes work to external processes, but a Marketplace plugin is judged on
EDT freezes and "slow operations on EDT" reports. Nothing in the tests asserts this.
*Fix:* run the plugin with `-Didea.is.internal=true` and the slow-operations assertions during the dogfooding
sessions; run `mutation-plugin-reviewer` on the whole diff as the plan already specifies; add a test that
`ExplorerPanel` refresh never touches the file system on the EDT.
*When:* Phase 3 (observe) and Phase 1 review task (fix).

**M5. "API scheduled for removal" is not yet cleared (plan Phase 1 task, unchecked).**
The spec makes this a requirement (decision 12) and the Verifier will fail on it, plus the `smRunner` shim is a
declared fragility ("smRunner-shim watch"). `sinceBuild=253` with open `untilBuild` means every future IDE release
can silently break the plugin.
*Fix:* run `verifyPlugin` on 253 and the newest EAP now; list the findings; fix. Keep the weekly non-gating
Verifier run (Phase 5) so breakage is seen before users see it.
*When:* Phase 1, then continuously.

**M6. Controller contract has known unsound edges that third-party adapters will hit (Verified from findings log).**
`mutation-controller-findings.md` entries 1-7 are all open. The ones that matter for a public release:
- #2: the single-mutant rerun argv is dart_mutant-shaped, so it is a de-facto contract with no schema.
- #3: Stryker.NET adapter id `stryker-net` vs folder `stryker_net` means hand-edited adapter files never invalidate
  results and `${historyDir}` is under the wrong folder. A silent stale-result bug. Cheap to fix now, a history/
  fingerprint migration after 1.0.
- #5: `nested` capability accepted by the schema, never passed to the adapter.
- #1/#6/#7: the contract test harness does not exercise `listTargets`, the wizard fixture test, or stdout-event
  adapters, so adapters can pass CI while broken.
Because ADR 0032 promises N/N-1 compatibility from 1.0, anything on this list that changes a contract field after
release becomes a protocol bump.
*Fix:* decide #2, #3 and #5 **before 1.0**; #1, #6, #7 are test infrastructure and can follow, but #6 should land with
Phase 5's `:core:adapterContractTest`.
*When:* Phase 1 for #2/#3/#5 (contract freeze), Phase 5 for the rest.

**M7. Feature parity gap between adapters is user-visible (Verified from tracks).**
`mutationparity`, `flakyparity` and `reuseparity` are open. Until done, PIT and Stryker.NET lack some of ignore
patterns, audit, single-mutant rerun, flaky detection, import-driven Outdated, and in-place mutant runs that dart_mutant
has. The capability model hides disabled actions, which is the right mitigation, but the listing says "Java, Dart
and C#" without qualification.
*Fix:* do not block 1.0 on parity; instead ship a **capability matrix** table in the README and the listing, generated
from the descriptors so it cannot drift. Finish `mutationparity` (closest, 21 left) before 1.0 if schedule allows;
defer flaky/reuse parity to 1.x with "Known issues" entries.
*When:* matrix in Phase 6; parity tracks as 1.1.

**M8. Security and trust model needs verification, not only design (Verified spec, behaviour Inferred).**
The plugin executes commands from `.mutation-controller.json` in the repo, so opening a hostile repository must not
run anything. The spec's rules (Trusted Projects gate, no command arrays in `.local.json`, no `${env:}` in argv[0],
no repo-relative argv[0] in pre-trust probes) are correct. Gaps: no test is named that proves **no process starts
before trust** on project open (wizard detection, `describe` probes, `GitChangedLines`, `PrerequisiteCheck`, the
`SurvivorHighlighterStartup` post-startup activity); the expanded command line is echoed (good) but a malicious
`${env:}` use in non-argv0 positions is not threat-modelled; `CopyRunPromptAction` is called out as a trust check.
*Fix:* add an integration test that opens an untrusted fixture project and asserts zero spawned processes (inject a
recording process runner); a short `SECURITY.md` and threat-model section; response channel for reports.
*When:* Phase 1 (trust task), asserted again in Phase 5 CI.

**M9. Documentation and listing assets do not exist in a publishable state (Verified).**
`ui/README.md` is stale (B1). There is no root `LICENSE` (Apache-2.0 is decided; only a vendored
`mutation-testing-elements` LICENSE exists), no `NOTICE`/third-party licence list (Jackson, networknt, Stryker
elements, PIT listener), no screenshots, no `pluginIcon.svg`, no CHANGELOG, no privacy statement. The Marketplace
requires a licence declaration and reviews descriptions and icons manually; a first-time rejection costs days.
*Fix:* Phases 1 and 6. Add a third-party licence report (`dependency-license-report` or equivalent) to the release
job. State plainly that the plugin collects no telemetry (if true).
*When:* licence and `NOTICE` at extraction (Phase 4); the rest Phase 6.

### Minor

**m1. Repository state is not release-shaped.** Committed or present: `__pycache__`, `.gradle`, `.kotlin`, `build/`,
`.intellijPlatform`, `.junie`, ad-hoc scripts (`compare_runs.py`, `run_timings.sh`, `measure_folder.sh`), `spikes/`.
Check `.gitignore` and the Phase 4 audit; the extraction should not carry them. *When:* Phase 4.

**m2. Plugin zip size and content unaudited.** Four candidate zips sit in `ui/build/distributions`. Check size and
that the zip contains no test fixtures, spikes, or the bundled Stryker HTML twice. *When:* Phase 2.

**m3. `plugin.xml` hard-requires `com.intellij.modules.json`** and registers a `JavaScript` JsonSchema provider.
On IDEs without the JS plugin (IDEA Community, Android Studio without it) the provider should be an optional
dependency in a separate config file or the extension silently does nothing. Spec decision 12 keeps JSON required;
verify the JS-namespaced extension does not break loading on an IDE with no JavaScript plugin. *When:* Phase 3
smoke on IDEA Community.

**m4. Settings reset/migration for users of the pre-1.0 builds** (0.10.x). Only the author has them, but the
`+w` version drop and settings rename should delete or migrate old PropertiesComponent keys. *When:* Phase 1.

**m5. Accessibility and HiDPI of custom UI** (`WrappedLabelPanel`, status icons, colour-only dots). Status uses
colour; ensure shape or text also differs (the status-presentation track did this for icons). Run the
`jetbrains-ux-expert` agent on first-run states. *When:* before the listing screenshots (Phase 6).

**m6. Uncommitted changes on the branch** (`ExplorerPanel.kt`, new `WrappedLabelPanel.kt`, version bump). Land or
discard before any release rehearsal. *When:* now.

**m7. Naming consistency.** Tests, README, ROADMAP and tool-window id still mix "Dart Mutation Testing",
"Mutation Explorer", "Mutation Test Runner". Pick the three nouns in the spec (decisions 1-2) and grep. *When:*
Phase 1.

## 4. Gaps in the existing plan (not covered by any track)

1. **Data-safety for in-place mutation** (M3b): stranded mutants after IDE kill.
2. **Open-repo-is-inert test** (M8).
3. **Capability matrix generated from descriptors** (M7).
4. **Third-party licence/NOTICE and privacy statement** (M9).
5. **Early CI** (B2): the plan puts it in Phase 5, after four phases of unguarded change.
6. **Non-author beta tester** (B5): the dogfooding gate is author-only.
7. **Support process**: issue templates, response expectations, who triages Marketplace reviews after publication.
   JetBrains expects vendors to respond; the plan ends at "post-publish checklist".

## 5. Recommended order

1. **Now (days):** fix B3 (two tests), land or revert uncommitted work, close `mutationcontroller`, fix duplicate
   registry entry, add a minimal PR workflow (B2).
2. **Contract freeze (before any public artifact):** decide findings #2, #3, #5 and the id rename; this is the
   last cheap moment to change fingerprints and history.
3. **Phase 1-2 of the release track:** identity, version scheme, trust gate and its test, first-run states,
   removal-scheduled API, listener delivery without `~/.m2`.
4. **Phase 3 dogfooding** with a non-author tester; log friction; run the four adapters (including StrykerJS) on Linux/macOS once.
5. **Finish `mutationparity`;** generate the capability matrix.
6. **Phases 4-7** as planned; add LICENSE/NOTICE, SECURITY.md, support process; tag `1.0.0-beta.1` on the `beta`
   channel first if the Marketplace allows it, since the spec already defines the channel.

Defer without guilt: flaky and reuse parity, Maven Central listener, VS Code front-end, score-trend view
(all already "Deferred past v1" in `IDEAS.md`).

## 6. Why this order

Identity and version scheme touch every artifact, so they go first. The contract freeze is the only change that gets
more expensive after release (ADR 0032 turns it into a protocol bump). Dogfooding is the long pole and finds the
failures unit tests cannot, so it should start as soon as Phases 1-2 make a usable build. Parity and polish raise
quality but do not change whether the plugin is safe to ship, so they follow the gate.

## 7. Limits of this audit

- `:ui:test`, `verifyPlugin`, `adapterContractTest` and any run in a real IDE were not executed.
- No external reviewers; threading findings (M4) and platform-API usage are sampled by grep, not read in full.
- Counts (tasks, files, tests) come from the working tree on 2026-11-28 and will drift.
