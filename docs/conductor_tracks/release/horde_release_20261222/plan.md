# Plan: Mutation Horde public release

Spec: [spec.md](spec.md). Flow: manual. Decisions are cited as "spec N".

Phases are numbered as in the release plan this track continues, so a phase number means the same thing in both
places. Every task is worked tests first where it changes code; its commit carries the task record in the body and
ends with `AI-Assisted: Claude`. Proposed default scope of every "Address <phase> review findings" task: bugs,
contract conformance, ADR and clarity; the owner confirms it when the review is back.

## State (2026-12-22)

- Phases 0-3 are done (spec § Origin). Phase 4 (extraction) is replaced by
  [`horde_extraction_20261222`](../../../conductor_tracks_completed/release/horde_extraction_20261222/plan.md); this track starts once that track is closed.
- Already in place: IPGP 2.20.1 (`build.gradle.kts`); `-PreleaseTag`, `PluginVersion` and `ReleaseTag` (`ui/build.gradle.kts`);
  `.github/workflows/ci.yml` runs `./gradlew test` on Ubuntu and Windows, the Dart and StrykerJS adapter tests, the
  `validation/` unit tests and `:ui:testUi` on both OS; `ConfigSchemaProviderFactory` registers the bundled config
  schema; `plugin.xml` carries the name, vendor and vendor URL.
- Not in place: Verifier jobs, contract-test jobs, release and weekly workflows, `CHANGELOG.md`, `RELEASING.md`,
  published schemas, the `-PintegrationIde=WS|RD` profile.

## Phase 4: Extraction

Replaced by [`horde_extraction_20261222`](../../../conductor_tracks_completed/release/horde_extraction_20261222/plan.md). No tasks here.

## Phase 5: CI and release gates
Goal: a tag runs every gate and publishes only when all pass.
Decisions: spec 8-16 (CI release gates), spec 11 (PhpStorm exemption), spec 17 (signing secrets).
In scope: `.github/workflows/`, `build.gradle.kts`, `ui/build.gradle.kts`, `core/build.gradle.kts`, `validation/`,
contract tests.

- [x] Task: Pinned Verifier and `NOT_DYNAMIC` fixture on IPGP 2.20.x
    Tests: a deliberately non-dynamic fixture plugin fails the build with `NOT_DYNAMIC`; ignored problems do not count toward `failureLevel` on 2.20.x (verified, not assumed; result recorded in spec § Facts); Verifier version is explicit in the build, not `latest`; the IDE to verify is a Gradle property.
- [x] Task: Verifier and contract-test jobs in the PR workflow
    Tests: `ci.yml` gains one Verifier job per IDE (IU 2025.3, IU newest, PyCharm newest, WebStorm newest; spec 8) pinned with `create(...)` and a Gradle property; `failureLevel` per spec 9 (report-only SCHEDULED_FOR_REMOVAL and PLUGIN_STRUCTURE_WARNINGS on PR); Verifier reports uploaded as artifacts; contract tests path-filtered to `core/`, `ui/`, `adapters/`, `validation/` and the build files (spec 12: Windows every adapter; Linux PIT Gradle and Maven, StrykerJS, wizard verification); StrykerJS adapter `node --test` with an 80% line-coverage gate, and on Windows with the fixture installed (`npm ci` in `adapters/strykerjs/test/fixture`) so `short-path.test.mjs` runs instead of skipping; the existing jobs (test, Dart, StrykerJS, Python, `testUi`) unchanged; permissions `contents: read`; green on a PR; ADR 0001 and ADR 0007 no longer say the Verifier is not in CI yet.
- [x] Task: Fast tier in `./gradlew test`
    Tests: the ADR 0005 compatibility tests (six assertions in five groups) run in `./gradlew test`; report schema validation; the bundled report schema equals the pinned upstream version; the dart_mutant descriptor does not declare `sample`. Each is checked present (and added where missing), with the test names listed in the commit body.
- [x] Task: `adapterContractTest` strictness, fixtures and tool versions
    Tests: `:core:adapterContractTest` runs `WizardFixtureVerificationTest` and the `vanilla` PIT fixtures end to end (the `missingInBuild` filter removed); with `-Dmutation.requireTools=true` every skip listed in spec 14 fails; the StrykerJS fixture is installed with `npm ci` from its lockfile; each cell asserts its executed-test count and that `describe` reports the version under test; the job fails on leftover changes under a fixture's `lib/`, `test/`, `HISTORY.md` or leftover `mshards` worktrees; the bundled listener jar runs through real `-I` and `maven.repo.local.tail` with an empty temporary `~/.m2`, including the Maven 3.8 refusal; the PIT Gradle preset takes `-PpitestVersion`.
- [x] Task: Release workflow
    Tests: tag `vX.Y.Z` on `main` only; oldest and newest of every product in `select { sinceBuild = "253" }` (about 18 jobs) with release `failureLevel` (spec 9) plus `verifyPluginStructure` with `ignoreWarnings=false`; contract matrix Windows, Linux, macOS-arm64 with the tool versions of spec 13 (dart_mutant 0.5.1 from the release asset with a hard-coded SHA-256, on `validation/dart`); `signPlugin` then `verifyPluginSignature`; listener rebuild SHA-256 equals the jar in the zip; `publishPlugin` `needs:` every gate; a `workflow_dispatch` dry run runs every gate and never publishes; GitHub release created when the upload succeeds; the four secrets read only by the publish job in the `release` environment, PRs and forks get none; `-beta.N` tags publish to `beta` only and a stable tag never double-publishes; a `publishFirstRelease` switch (or equivalent) skips `publishPlugin` for `v1.0.0` (Phase 7).
- [x] Task: Weekly non-gating workflow
    Tests: full `select` plus newest EAP of IU and PyCharm without the exemption; opens an issue when PS 263 passes or when the smRunner shim goes (spec 7); canary of the tool versions in spec 13 opens or updates an issue; never gates a release.
- [x] Task: Docs and link checks
    Tests: offline unit test checks every in-IDE docs link's format, tag placeholder and that the target file exists; nightly first-party link check (`check_links.py`, no third-party action) opens an issue on failure and never gates; a CI check fails if anything under a published `schema/*/vN/` changes.
- [x] Task: Address Phase 5 review findings
    Tests: (review of 2026-12-22, `mutation-plugin-reviewer`, verdict block; consults required: none) `-PpluginZip` wires `verifyPluginSignature` to the signed zip and `publishPlugin` to that zip only (`checkPublishArchive`, run by the dry run and the publish job; a second invocation with `signPlugin` UP-TO-DATE still uploads the signed zip); the listener's `src/main` is LF on every checkout (`.gitattributes`), so the Windows rebuild matches the bundled jar; the PIT and Stryker.NET wizard fixtures run the tool version of the cell (`WizardFixtures.pinToolVersions`) and their describe is checked and logged (`ContractGate.checkTool`); the PR path filter covers `.github/actions/` and `.github/scripts/`; IDE notations and tool versions from external feeds are validated before a shell sees them, and weekly passes the IDE through `env`; release `tools` needs `info`; the Maven 3.8 test asserts the missing `pit-listener` lookup; `docs-tag.properties` sits under the `release` package path; the workflow scripts are executable in git. Owner decisions (spec § Clarifications): .NET SDK 10 only, the Stryker.NET adapter and its fixtures retargeted to net10.0 (adapter 1.2.0); the release workflow runs the fast tier (`test`, needed by `publish`); the nightly link check is first-party (`check_links.py`) and follows the in-IDE links resolved at main. Recorded for Phase 6: the `publish` retry recovery (RELEASING.md) and the published-schemas check matching nothing until the schemas are published.

## Phase 5b: IDE integration tests, open items (ADR 0007)
Goal: the IDE-tests work is finished here: its local profile, its budget and its review.
Decisions: spec 22.
In scope: `ui/build.gradle.kts`, `ui/src/testUi/`, `.github/workflows/ci.yml` (the `testUi` job), `README.md`.

- [x] Task: Local-only profile `-PintegrationIde=WS|RD`
    Tests: `-PintegrationIde=WS` runs the smoke scenario under Starter on WebStorm, and `RD` on Rider (the Starter-drives-Rider spike); without a local IDE or licence it fails naming the missing licence, with an exit distinct from a test failure; CI never selects it (`ci.yml` has no `integrationIde`); no licence key in the repo or job logs (secret scan).
    Note: needs a licensed WebStorm and Rider on the owner's machine; the owner runs the `RD` case.
- [x] Task: `testUi` on IntelliJ IDEA newest
    Tests: the `testUi` job runs on IDEA 2025.3 and the newest release (ADR 0007 product split) on both OSes, the IDE version a Gradle property; ADR 0007 no longer says CI runs 2025.3 only.
- [x] Task: `testUi` suite budget
    Tests: the suite stays under 15 minutes per OS in CI (measured 2026-12-22: about 28 on Windows, 24 on Linux), or the owner raises the budget in ADR 0007 with the measured times and the reason; the choice is recorded in spec § Clarifications; ADR 0007's "Not met yet" line goes either way.
    Note: on 2026-12-22 a Windows run timed out at the 40-minute step limit (run 51130174284): same runner image, same plugin code, every step 1.3-1.6x slower than run 51116873042 (29.5 min). A slow host alone exceeds the limit, so a sharded job beats a higher limit.
    Note: until then the owner raised the CI limits on 2026-12-22: both `testUi` run steps 60 minutes, the job 75 (Windows timed out at 40 in 2 of 3 runs with every test that ran passing). The 15-minute suite budget is unchanged; this task stays open.
    Note: done 2026-12-24. Five shards (`3c44da5d`); warm-cache run 51433626277: every `testUi` step 6.5-15.8 minutes, Windows IDEA 2026.3.2 shard 1 at 15.8. The owner raised the budget to 20 minutes in ADR 0007, equal to the step limit (spec § Clarifications); no sixth shard. ADR 0007 has no "Not met yet" line any more.
- [x] Task: `RerunMutantScenarioTest` intermittently finds a stored report after a mutant rerun
    Tests: the cause is named (the product stores a rerun's result, or the scenario starts a full run) and fixed where it lies; a regression test reproduces it without the IDE if the cause is in `core`; the scenario passes 10 consecutive Linux CI runs.
    Note: run 51130174284 (Ubuntu, 395bb0b6) failed at line 52: a second report and history entry `20261222T181851793Z` appeared 23 s after the full run's; it passed on Ubuntu at 6346cb3d, 59629051 and fddd8dac with the same `ui/` code. idea.log does not show what wrote it; the artifact `testui-logs-Linux` of that run has the screenshot.
    Note: done 2026-12-23. The cause was in the scenario: "Re-run this mutant" stores a subset run by design and the scenario raced that store (`acebf2ae`, `583bb79b`); nothing in `core`. 10 consecutive green Linux shard-5 jobs (2025.3 and 2026.3.2): run 51326528186; run 51333681741 attempts 1-5; run 51433626277.
- [x] Task: `mutation-plugin-reviewer` on the IDE-tests code (`ui/src/testUi/`, the `testUi` task and CI job); act on its "Consults required" line
    Tests: none (review).
- [x] Task: Address IDE-tests review findings
    Tests: (review of 2026-12-23, `mutation-plugin-reviewer`, approve with changes; consults required: none) the Re-run this mutant scenario waits through the Explorer's reload after the stored rerun; `Survivors.perform` waits until the queued action ran or was rejected (no fixed sleep); `RunConsole.running` reads on the EDT; the licence copy of the local profile is removed after the run; `LicenceKeyScanTest` scans every tracked file; the shard check's naming rule is stated; ADR 0007, the spec and CONTEXT.md ("Re-run this mutant" reruns the file for a file-target-only adapter) agree; the testUi steps time out at 20 minutes (budget enforced); the IDE cache is keyed by OS and release only (within the 10 GB repository limit). Fixture copies stay on a failed scenario on purpose (its logs); text lookups stay (low).

## Phase 6: Listing, docs and changelog
Goal: everything a Marketplace visitor and a first-time user reads exists and is accurate.
Decisions: spec 18 (changelog), spec 19-20 (schemas, docs links), spec 21 (listing), spec § Release process.
In scope: `ui/src/main/resources/META-INF/plugin.xml`, `CHANGELOG.md`, `README.md`, `docs/`, `RELEASING.md`,
schemas, `.github/`.

- [x] Task: Changelog tooling
    Tests: `org.jetbrains.changelog` renders the current version's section into `<change-notes>`; `get(version)` on a missing section fails the release job; a CI check fails a section lacking the four "Adapter contract" lines (protocol, config, report schema, mutant ids), each "no change" or change plus migration; a beta tag renders `[Unreleased]` with a pre-release header and creates no section; Known issues section present; "Platform support" section format documented.
    Note: the Gradle plugin is a new dependency, approved (spec 18).
    Note: the CI check is `ChangelogRulesTest` in the fast tier (every released section) plus the release build itself (the section it renders, beta included); `patchChangelog` refuses to run without a stable `-PreleaseTag`.
- [x] Task: Schemas on GitHub Pages and bundled config schema
    Tests: `schema/protocol/v1.json` and `schema/config/v1.json` published with the URL as `$id`; schemas allow unknown properties; the plugin bundles the config schema, registers it through a `JsonSchemaProviderFactory` and never fetches a URL; report schema not republished (upstream `$id` and pinned version referenced).
    Note: the protocol schema is open, the config schema strict (spec § Clarifications, 2026-12-23); the Pages site is served from `main` / root once the owner enables it.
- [x] Task: Config reference generated from the schema, README and adapter-authoring guide updates
    Tests: generated config reference lists every schema property (a test fails on a missing one); `docs/adapter-authoring.md` states the N/N-1 rules, additive-only, the `stableIds` promise and the deprecation window (spec 18); README tells beta users to switch back to Stable after the fix ships; README states the Maven >= 3.9, PIT 1.30.x, dart_mutant 0.5.1, Stryker.NET 5.x, Node >= 22 and project-installed StrykerJS 10.x (plus a vitest, jest or mocha runner plugin for per-test data) requirements and the privacy statement; the config reference lists the `stryker-js` dialect; `AdapterAuthoringGuideTest` green.
- [x] Task: Listing content in `plugin.xml` and Marketplace fields
    Tests: description opens with exactly "Mutation testing for Java, JS/TS, Dart and C#." (46 characters) then Features, Getting started (3 steps), Requirements, adapter-protocol pointer, Privacy, as spec 21; tags as spec 21; Source, Issues, Documentation (tag-pinned), License and Getting Started URLs public and reachable.
    Note: check the exact label and gesture for running from the Project view (`MutationRunConfigurationProducer`) before the Getting-started text is final.
    Note: done 2026-12-23. Tags and URLs in `docs/marketplace-listing.md`; the repository is public with issues enabled, and the `vX.Y.Z` URLs resolve once the tag is pushed (checked again at the Phase 7 upload). The gesture is read from the producer (context menu Run 'Mutate <target>'), not yet seen in a running IDE.
- [ ] Task: Screenshots and GIF
    Tests: five stills plus one GIF as spec 21 (order, size, light theme, captions, synthetic sample project, four IDEs); a scan of each image for paths and names finds none.
    Note: Human captures.
- [x] Task: `RELEASING.md`
    Tests: contains the five steps of spec § Release process and each checklist item (dynamic-unload smoke, smRunner-shim watch, PhpStorm exemption review, token expiry reminder, post-launch tag request); a link test confirms every referenced workflow and script exists.
    Note: also holds the `publish` retry recovery recorded in Phase 5; `release.yml` keeps the signed zip as the `plugin-zip-signed` artifact for it.
- [x] Task: Address Phase 6 review findings
    Tests: (review of 2026-12-23, `mutation-plugin-reviewer`, on 9cfaf228..9d3b5a03 without Screenshots; approve with changes; consults required: none; scope awaits the owner) guide § 10 and ADR 0005 state the baseline reset as `BaselineRules` does (a `stableIds` adapter resets on a major adapter change only); "contract major" defined (which protocol and config versions a published vN covers, any schema edit means a new vN), `PublishedSchemasTest` compares against the highest published vN, the term in CONTEXT.md; the README beta repository URL scoped to this plugin; RELEASING.md no longer says the signing dry run gates a tag, and says which version `main` holds after the release PR; the `plugin-zip-signed` artifact survives a job rerun (`run_attempt` in its name) and the recovery text matches; the description says Configuration wizard, `Mutate <path>`, and that Copy as Prompt adds a default template; README Dart line "with Flutter"; `ConfigReferenceTest` compares property paths, not names; `ChangelogRulesTest` checks a non-empty `[Unreleased]`; a root `.nojekyll`; the descriptor schema's dead `$id`; the guide says where the report schema comes from; CONTEXT.md gains Adapter contract and Beta channel. Open: the Run 'Mutate' entry in Rider's Solution Explorer (check at the Rider screenshot; the description also names the Explorer's Run).
    Note: scope confirmed by the owner 2026-12-23 ("fix all"). The beta repository is the plugin-scoped `.../plugins/beta/<numeric id>` (Marketplace docs); the id exists only after the first upload, so RELEASING.md's checklist fills it in.

## Phase 7: First publication
Goal: 1.0.0 is live and the monorepo copy is gone.
Decisions: spec 3 (first upload manual), spec 11 (moderation), spec 17 (signing).
In scope: this repo's release; the monorepo cleanup is the owner's.

- [ ] Task: Vendor setup and signing material
    Tests: personal vendor `rynasiewicz` on the Marketplace with the alias email and this repo's URL; RSA-4096 self-signed cert and passphrase-encrypted key generated with `openssl`, 10 years, stored in the password manager (not on disk, not in the repo); the four secrets set in the `release` environment restricted to `v*` tags; a PR from a fork can read none; token expiry date recorded in `RELEASING.md`.
    Note: Human only; the agent never handles the key or the token.
- [ ] Task: Local signed build and signature verification
    Tests: `signPlugin` with the real certificate then `verifyPluginSignature` passes on the 1.0.0 candidate zip; the zip SHA-256 equals the one in spec § Release candidate.
    Note: Human runs the signing; the agent gives the steps.
- [ ] Task: Dynamic-unload smoke on 2025.3 and newest
    Tests: install without restart, run a mutation, unload, reinstall with `ide.plugins.snapshot.on.unload.fail=true`; the `DynamicPlugins` log shows no "unload failed".
    Manual: needs real IDE installs and a developer watching the unload log.
- [ ] Task: Tag `v1.0.0`: gates run, signed zip produced, publish step skipped
    Tests: the tag run passes every release gate and attaches the signed zip and its SHA-256 to a draft GitHub release; `publishPlugin` is skipped for this tag only (manual first upload); the zip SHA-256 equals the one in spec § Release candidate.
    Note: Human pushes the tag (the agent never pushes release tags). The automated publish path is first exercised by 1.0.1; until then only by the `workflow_dispatch` dry run (a `-beta.N` tag publishes for real).
- [ ] Task: Manual first upload
    Tests: the CI-built 1.0.0 zip is uploaded through the Marketplace UI; listing fields reviewed against Phase 6; moderation handled per spec 11; a held update is answered with a follow-up patch tag; the GitHub release is published when the upload succeeds.
    Note: Human only; the Marketplace is a production system, so the agent gives exact steps.
- [ ] Task: Delete the plugin copy from the monorepo (owner, in the monorepo)
    Tests: one monorepo commit removes `monorepo:mobile/app/tool/mutation/`, the reviewer rule in `monorepo:mobile/app/CLAUDE.md` and the `tool/mutation/**` excludes in `monorepo:mobile/app/analysis_options.yaml`; `mobile/app` runs a mutation run from the Marketplace-installed plugin; `flutter analyze` and `flutter test -r failures-only` clean there; the follow-ups listed in the extraction track's final section are done.
    Note: only after the first publish succeeded. The owner performs it; this repo records only that it happened.
- [ ] Task: Post-publish checklist
    Tests: marketplace@jetbrains.com emailed asking for Java, Kotlin, Dart, JavaScript and TypeScript tags (those not already available); friction entries F11 and F12 (spec § Carried-over open items) filed as GitHub issues labelled `dogfooding`; 1.x follow-ups (CLI/CI mode, Maven Central listener, structured `describe` errors, command-change console line, SchemaStore filing) and the open entries of `docs/known-issues.md` the owner picks filed as issues; SchemaStore config-schema filing scheduled once the config file name is final.
- [ ] Task: `mutation-plugin-reviewer` on the whole track's diff
    Tests: none (review). Run after the last task and before the track closes; act on its "Consults required" line.
