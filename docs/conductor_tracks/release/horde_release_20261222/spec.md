# Specification: Mutation Horde public release

Track: `horde_release_20261222`. Companion plan: [plan.md](plan.md).

**Flow:** manual

Why manual: signing, the first Marketplace upload, the PhpStorm report to JetBrains and the IDE smoke tests are
owner actions, not agent work.

Paths are relative to this repository's root. Terms follow [`CONTEXT.md`](../../../../CONTEXT.md). Monorepo paths are
written `monorepo:<path>`; the monorepo is read only from this track.

## Origin

The release work was planned in the monorepo as track `mobile_mutationrelease_20261122`, with its decisions taken in
26 closed decision tickets. Its Phases 0-3 are done there: pre-release code fixes (identity, version scheme, contract
compatibility tests, History migration, trust gate, first-run states, icons), adapter distribution (bundled
reproducible listener, `-I` init script and `maven.repo.local.tail`, pinned ranges, adapter extraction) and the
dogfooding gate. Its Phase 4 (extraction) is replaced by
[`horde_extraction_20261222`](../../../conductor_tracks_completed/release/horde_extraction_20261222/plan.md). This track carries its open Phases 5-7 and the
decisions they rely on; the decisions are restated below, so nothing here needs the monorepo to be read.

## Goal

A **repeatable** release process for the plugin, whose first run publishes **1.0.0** on the JetBrains Marketplace.
Every later release is "merge a release PR, push a tag".

## Scope

In: CI release gates, listing and docs, changelog, schemas, signing, first publication, the written release checklist
(`RELEASING.md`), and the open items of the IDE-tests work (ADR 0007) that are not CI. v1 adapters: PIT, dart_mutant,
Stryker.NET and StrykerJS.

Out: running outside the IDE as a supported product (the CLI and CI mode stay 1.x), publishing the listener to Maven
Central, structured `describe` errors, a "commands changed since last run" console line, Solution Explorer score
decoration in Rider. SchemaStore filing may follow the release.

## Key decisions

These are settled; the plan cites them by number.

**Identity and versions**

1. Name "Mutation Horde", Apache-2.0, plugin id `pl.rynasiewicz.mutationtestrunner` (immutable after the first upload;
   no code or config hard-codes it, it is read from `plugin.xml` or a Gradle property). Personal vendor `rynasiewicz`,
   a dedicated contact alias (never a work address), vendor URL this repository.
2. Plain SemVer from `1.0.0`. The release version comes from the tag (`-PreleaseTag`); a local build is
   `x.y.z-dev.<shortsha>` and is never uploaded. Major = a protocol bump dropping N-1 or a config key removed;
   minor = a feature, a new protocol or config version while N-1 stays supported, or a `sinceBuild` raise;
   patch = fixes.
3. A `vX.Y.Z` tag on `main` makes CI build, verify, sign and publish. Trunk-based; release branches only when a
   back-port is needed. The first upload is manual (Marketplace rule); no local publishing after it.
4. Stable by default. A `vX.Y.Z-beta.N` tag publishes to a custom `beta` channel for risky releases (protocol bump, new
   adapter, major); promotion is a normal `vX.Y.Z` tag at the owner's discretion. No double-publishing. The README
   tells beta users to switch back to Stable once the fix ships.
5. `sinceBuild` 253, open `untilBuild`. Raised only when forced (the smRunner implicit-dependency shim removed, an API
   gone), as a minor bump, announced in the changelog's "Platform support" section (naming the last release that
   supports the dropped build) plus a one-line minimum-IDE note in the listing. No backports, except security fixes
   from an on-demand `release/1.x` branch cut from the last compatible tag.

**Platform**

6. `com.intellij.modules.json` stays a required dependency. The plugin claims every IntelliJ-based IDE its
   dependencies allow, PhpStorm 2026.3+ included. Install and uninstall without restart is a v1 requirement: the
   Verifier fails on `NOT_DYNAMIC`, and a manual dynamic-unload smoke runs per release.
7. The 263 IDEs reach the SM test runner (`intellij.platform.smRunner`) through the platform's soft implicit
   dependency for external plugins. A release-checklist item watches for that shim's removal; the fix then is to raise
   `sinceBuild` to 262 or later and declare the module.

**CI release gates**

8. **Verifier IDEs:** one IDE per GitHub job, pinned with `create(...)` (never `recommended()`), passed as a Gradle
   property. PR: IU 2025.3, IU newest, PyCharm newest, WebStorm newest. Release tag: oldest and newest of every product
   in `select { sinceBuild = "253" }` (about 18 jobs). Weekly cron, non-gating, opens an issue: the full `select` plus
   the newest EAP of IU and PyCharm.
9. **`failureLevel`:** fail on PR and release: COMPATIBILITY_PROBLEMS, INTERNAL_API_USAGES, OVERRIDE_ONLY_API_USAGES,
   NON_EXTENSIBLE_API_USAGES, INVALID_PLUGIN, NOT_DYNAMIC, MISSING_DEPENDENCIES. Report on PR, fail at release:
   SCHEDULED_FOR_REMOVAL_API_USAGES, PLUGIN_STRUCTURE_WARNINGS. Report only: DEPRECATED_API_USAGES,
   EXPERIMENTAL_API_USAGES. The release job also runs `verifyPluginStructure` with `ignoreWarnings=false` and
   `verifyPluginSignature` after `signPlugin`. Verifier reports are always uploaded as artifacts. No
   `teamCityOutputFormat` (it cannot be combined with NOT_DYNAMIC).
10. **Gradle plugin and Verifier:** IntelliJ Platform Gradle Plugin 2.20.x (2.20.1 in `build.gradle.kts` today) with
    an explicit Verifier version (never latest). Whether ignored problems count toward `failureLevel` on 2.20.x is
    verified, not assumed. A deliberately non-dynamic fixture proves `NOT_DYNAMIC` fails the build.
11. **PhpStorm 2026.3 exemption.** The Verifier reports the five SM test-runner classes (`SMTestLocator`,
    `SMTRunnerConsoleProperties`, `SMTestRunnerConnectionUtil`, `ServiceMessageBuilder`, `SMTestProxy`) unresolved on
    PhpStorm 2026.3 (PS-263.7307.215), though a runtime smoke test on that build ran a mutation and opened a report
    with no class error. Root cause: the Verifier builds its classpath only from declared dependencies and does not
    model the 263 implicit soft dependency; IU 263 reaches the module only through an incidental dependency chain.
    - Policy: a gate exemption is allowed only when a runtime smoke test proves a finding false, scoped to the named
      problems on the named build; everything else still fails. An exemption never extends to a new build by itself.
    - Mechanism: a Verifier ignored-problems file passed only to the PS 2026.3 job through a Gradle property, one entry
      per class as `<plugin id>::Access to unresolved class <FQN>` (the empty version matches every plugin version),
      each commented with the smoke-test evidence and the bug report link.
    - Lifecycle: the weekly sweep runs without the exemption and opens an issue once PS 263 passes; the exemption is
      then deleted. A release-checklist line reviews it every release.
    - Report: a YouTrack MP issue (subsystem Plugin Verifier) with a PS-263 vs IU-263 repro, the incidental-chain
      explanation and MP-7234 as precedent. Its link is the removal trigger.
    - Rejected: an optional `<depends>` on `com.intellij.platform.testRunner` (fails MISSING_DEPENDENCIES on 253), a v2
      module dependency (needs `sinceBuild` >= 262), waiting for a fixed Verifier.
    - Marketplace moderation: if its Verifier flags PS 2026.3, reply to marketplace@jetbrains.com with the bug report and
      the smoke evidence. Never restrict IDE compatibility to pass moderation; accept a PS 2026.3-only incompatible
      mark with a known issue in the listing; if it blocks the upload, escalate through the bug report, not the code.
12. **Adapter contract tests (OS matrix):** PR, path-filtered to the plugin, controller and adapter sources: Windows
    runs every adapter; Linux runs PIT (Gradle and Maven), StrykerJS and the wizard verification. Release, blocking:
    Windows, Linux and macOS-arm64 (dart_mutant 0.5.1 has no Intel-mac binary), each running PIT, dart_mutant,
    Stryker.NET, StrykerJS and the wizard verification. dart_mutant runs on the `validation/dart` fixture (small,
    pure Dart).
13. **Tool versions:** PIT 1.30.0 and the newest 1.30.x, on Gradle and Maven (the Gradle preset takes a
    `-PpitestVersion` property). dart_mutant exactly 0.5.1, from its GitHub release asset with the SHA-256 hard-coded
    in the workflow. Stryker.NET 5.0.0 and the newest 5.x, each on .NET SDK 10 alone (the only supported SDK since
    .NET 8 and 9 reached end of support on 2026-11-10; Stryker.NET 5 and the adapter run on net10.0). StrykerJS 10.1.1
    (and the newest 10.x, warning expected) on Node 22 and the newest LTS with the vitest runner, JS and TS fixtures.
    Every cell asserts that `describe` reports the version under test. Weekly canary, non-gating, opens or updates an
    issue: newest PIT 1.30.x and newest minor, newest dart_mutant, newest Stryker.NET major, newest StrykerJS 10.x and
    major.
14. **Contract-test strictness:** `-Dmutation.requireTools=true` turns every skip (`assumeTrue`, `ToolGate.Skip`,
    Stryker.NET's `dotnetAvailable`, StrykerJS's missing `node` or fixture `@stryker-mutator/core`) into a failure;
    each cell asserts its executed-test count; the job fails on leftover changes under a fixture's `lib/`, `test/`,
    `HISTORY.md` or leftover `mshards` worktrees. The bundled listener jar runs through the real `-I` and
    `maven.repo.local.tail` routes with an empty temporary `~/.m2`, including the Maven 3.8 refusal. The release job
    rebuilds the listener and checks its SHA-256 equals the jar in the plugin zip.
15. **Fast tier (`./gradlew test`, every PR):** the ADR 0005 compatibility tests with the frozen N-1 adapter fixture;
    report schema validation and a check that the bundled report schema equals the pinned upstream version; an
    assertion that the dart_mutant descriptor does not declare `sample`.
16. **What "released" means:** the release job ends when the Marketplace upload succeeds; the GitHub release is created
    then. Moderation is handled outside CI. A held update is answered with a follow-up patch tag; tags are never
    deleted.

**Signing**

17. The owner generates a self-signed RSA-4096 certificate and a passphrase-encrypted key with `openssl`, valid 10
    years (the Marketplace re-signs every upload; no public CA). Canonical copy in the owner's password manager, never
    on disk or in the repo. `CERTIFICATE_CHAIN`, `PRIVATE_KEY`, `PRIVATE_KEY_PASSWORD` and `PUBLISH_TOKEN` are secrets
    in a GitHub `release` environment restricted to `v*` tags; only the publish job reads them, PRs and forks get none.
    The token is rotated yearly or on suspicion (expiry reminder in the checklist). Loss or leak: new pair, update the
    secrets, revoke the old token, note it in the changelog; no escrow. Before the first release the owner signs
    locally with the real certificate and runs `verifyPluginSignature`. The agent never handles the key or the token.

**Changelog, schemas, docs**

18. A hand-written `CHANGELOG.md` (Keep a Changelog) ships; a draft generated from conventional commits seeds each
    release's entries and is edited by hand, never published raw. `org.jetbrains.changelog` (an approved new
    dependency) renders the current version's section into `<change-notes>`; `get(version)` failing on a missing
    section is a release gate. Every release section has a fixed "Adapter contract" subsection of four lines
    (protocol, config, report schema, mutant ids), each "no change" or the change plus migration, and a "Known issues"
    section; a CI check requires both. Deprecation follows the N/N-1 window (ADR 0005): announced in a minor release
    with a run-time warning naming the removal version, removed no earlier than the next protocol major.
    `patchChangelog` runs in a "release x.y.z" PR merged before the tag; CI only reads the file. Beta tags render
    `[Unreleased]` with a pre-release header and create no section.
19. The protocol and config schemas are published on GitHub Pages at one fixed URL per contract major
    (`.../schema/protocol/v1.json`, `.../schema/config/v1.json`), the URL being the schema's `$id`. A published major
    never changes (a CI check fails on any change under a published `vN/`). The protocol schema stays open (unknown
    properties allowed, ADR 0005); the config schema stays closed (an unknown key is an error, ADR 0006). The report schema is not republished: the upstream `$id` and pinned version are referenced. The plugin
    bundles the config schema, registers it with a `JsonSchemaProviderFactory` and never fetches a schema URL.
    SchemaStore: config schema only, once v1 and the config file name are final.
20. In-IDE docs links point at the release tag, the version put in at build time. An offline unit test checks each
    link's format, tag placeholder and that the target file exists; a nightly first-party link check opens an issue on failure and
    never gates.

**Listing**

21. The description opens with "Mutation testing for Java, JS/TS, Dart and C#." (46 characters, the card summary),
    then Features, Getting started (3 numbered steps), Requirements, a one-line pointer to the adapter-protocol docs
    (no "bring your own tool" claim), and Privacy (no telemetry, no network calls of its own; build tools may still
    download dependencies).
    - Features: setup wizard; Run-window results (live for PIT, dart_mutant and StrykerJS, at the end of the run for
      Stryker.NET) with Open Test; survivors highlighted in the editor; per-folder score and change since the previous
      run in the Mutation Explorer; opening a CI report (Stryker JSON); Copy as Prompt.
    - Requirements: IntelliJ-based IDE 2025.3+, language to IDE (Java/Kotlin and Dart/Flutter: IntelliJ IDEA or Android
      Studio; JavaScript/TypeScript: WebStorm or IntelliJ IDEA Ultimate; C#: Rider); PIT 1.30.x with Gradle or Maven
      3.9+, dart_mutant 0.5.1 with Flutter, Stryker.NET 5.x with .NET SDK 10+, project-installed StrykerJS 10.x with
      Node 22+ (plus a vitest, jest or mocha runner plugin for per-test data); tested on Windows, Linux and macOS (Apple
      silicon). PhpStorm stays compatible but is not named. Rider scores are claimed only in the Mutation Explorer.
    - Tags: Testing, Code Quality, C#, Maven, Tools Integration, Mobile, JavaScript, TypeScript (any the Marketplace
      lacks goes into the post-publish tag request, with Java, Kotlin and Dart).
    - Marketplace fields: Source, Issues, Documentation (pinned to the tag), License (`.../blob/vX.Y.Z/LICENSE`) and
      Getting Started, each public and reachable at upload time.
    - Media: five stills of at least 1200x760 plus one GIF, light theme, short captions, a synthetic sample project, no
      real paths, user names or Git authors, in order: a survivor highlighted in the editor; the Run window filling
      live (the GIF); the Mutation Explorer; the setup wizard; a CI report opened as a run. Spread across Java in
      IntelliJ IDEA, Dart in Android Studio, TypeScript in WebStorm and C# in Rider (end-of-run mode).

**IDE integration tests (ADR 0007), not CI**

22. The `testUi` CI job is done (extraction track Phase 5). Still open: the local-only profile
    `-PintegrationIde=WS|RD` (Starter driving WebStorm and Rider) is not built here; the suite's budget is under 15
    minutes per OS, and CI measured about 28 (Windows) and 24 (Linux); the IDE-tests work never had its whole-track
    review. The rule that a passing `:ui:testUi` scenario may tick a mechanical dogfooding case (cancel mid-run, scoped
    Rerun Failed, delta rerun, IDE restart between runs) was written into the dogfooding gate on 2026-12-19 and needs
    no further task; it applies to the release-candidate session in this track's checklist.

## Release process (the repeatable part)

Written as `RELEASING.md` in Phase 6, executed for 1.0.0 in Phase 7:

1. Release PR: `patchChangelog`, Adapter contract and Known issues sections, version in the PR title; merge.
2. Candidate zip session per changed adapter (one session; for 1.0.0, the dogfooding sign-off already covers it).
3. Tag `vX.Y.Z` (or `-beta.N`, which publishes for real to `beta`) on `main`. CI: every Verifier job, the contract
   matrix, the signed zip, the reproducible-listener check, `publishPlugin` `needs:` all. The dry run is a
   `workflow_dispatch` that runs every gate and never publishes. For 1.0.0 only, `publishPlugin` is skipped and the
   owner uploads the CI-built zip by hand.
4. Checklist: dynamic-unload smoke (`ide.plugins.snapshot.on.unload.fail=true`) on 2025.3 and newest; smRunner-shim
   watch; PhpStorm exemption review; token expiry reminder; post-launch tag request to marketplace@jetbrains.com.
5. A held update is answered with a follow-up patch tag; tags are never deleted.

## Facts to verify while doing the work

- The exact label and gesture for running from the Project view (`MutationRunConfigurationProducer`) before the
  Getting-started text is final. **Read from the code 2026-12-23:** a `LazyRunConfigurationProducer`, so the Project view's
  context menu offers *Run 'Mutate <target>'* (the configuration name, `Mutate ` plus the file or folder, or the
  workspace) for a file or folder of a configured, trusted workspace.
- Whether ignored problems count toward `failureLevel` on IPGP 2.20.x. **Verified 2026-12-22: they do not**, on IPGP
  2.20.1 with Verifier 1.411 against IU-253.28294.334. IPGP reads each IDE's `verification-verdict.txt` (and
  `report.md` for NOT_DYNAMIC); an ignored problem is left out of the verdict ("Compatible") and listed in the
  report's `ignored-problems.txt`. `ui/verifier-fixture/check.sh` proves it: without ignores the fixture fails with
  `[COMPATIBILITY_PROBLEMS, NOT_DYNAMIC]`, with its one unresolved class ignored it fails with `[NOT_DYNAMIC]` only.
  The ignored-problems file accepts `//` comment lines. A package missing as a whole is reported as "Package '<p>'
  is not found", not "Access to unresolved class <FQN>"; an ignore entry has to match the description the Verifier
  prints.
- Whether the bundled config schema registration (`ConfigSchemaProviderFactory`) already meets decision 19 or still
  needs the published `$id`.

## Carried-over open items

- Dogfooding friction entries still open, both Minor, to become GitHub issues labelled `dogfooding` after publication:
  F11, dart_mutant on a fresh clone needs `dart pub get` first, else `listTargets` stalls 300 s and exits 64 "No
  related tests"; F12, `${jobs}` stays unresolved without the gitignored `.mutation-controller.local.json`.
- The dogfooding sign-off line in the monorepo holds placeholders, not a zip SHA-256. The candidate zip's SHA-256 is
  therefore recorded in this spec (§ Release candidate) by the owner before Phase 7 compares against it.

## Release candidate

(filled in by the owner: date, commit, zip SHA-256, IDE build)

## Clarifications

Recorded 2026-12-22 during Phase 5, for the owner to confirm:

- IPGP's `select {}` defaults to the project's own product type, so the release Verifier matrix lists its 11 products
  explicitly (oldest and newest of each: 22 jobs).
- PhpStorm newest is 2026.3.2 (PS-263.9005.83). The exemption file is scoped to PS-263.7307.215; the PS-2026.3.2
  job runs without it and may fail the release until the owner smoke-tests that build. **Owner decision.**
- Flutter for CI is pinned to 3.44.4 (the spec names no version).
- **Decided 2026-12-22 (owner): the nightly link check is first-party** (`.github/scripts/check_links.py`, Python
  standard library only) instead of lychee, so it adds no dependency.
- `ReleaseTag` accepts only `vX.Y.Z` and `vX.Y.Z-beta.N`; any other pre-release suffix is refused.
- Wizard fixtures may carry `verifiedTargets` when verification lists more targets than discovery (dart_mutant
  `plain`: `listTargets` also lists the `lib` folder, 3 against 2).
- The smRunner-shim watch in `weekly.yml` is a proxy: the SM classes are unresolved on a non-PhpStorm IDE.
- YouTrack MP report for the PS 263 Verifier problems: (link to be recorded by the owner).

From the Phase 5 review (2026-12-22), open for the owner:

- **Decided 2026-12-22 (owner): .NET SDK 10 only** (spec 13 updated). The Stryker.NET adapter targets net10.0
  (adapter 1.2.0; Stryker.NET 5 itself already needs the .NET 10 runtime), and so do the fixtures' and validation
  projects; the multi-targeted `Multi` fixture keeps net8.0;net10.0 and is only built. The wizard's `dotnet`
  prerequisite asks for SDK 10 or newer. CI installs SDK 10 alone.
- **Decided 2026-12-22 (owner): the release workflow runs the fast tier.** Job `test` (`./gradlew test` on Ubuntu
  and Windows) on the tagged commit; `publish` needs it.
- **A retried `publish` can stick:** if `publishPlugin` succeeded and `gh release create` failed, a rerun fails at
  the Marketplace (duplicate version). RELEASING.md (Phase 6) gets the manual recovery: create the GitHub release by
  hand from the job's signed zip.
- **The published-schemas check matches nothing yet:** no `schema/<name>/vN/` exists. Phase 6 publishes the schemas
  exactly there and adds an assertion that the pattern matches at least one tracked file.

From Phase 5b (2026-12-22), decided by the owner:

- **`testUi` budget: sharded.** The suite is split into shards by scenario class (`-PtestUiShard=<n>`, the shard
  list in `ui/src/testUi/shards.properties`, every scenario class in exactly one shard, checked by the build); CI runs one job per
  OS, IDE and shard. The budget of ADR 0007 applies to each shard job's `testUi` step.
- **`RerunMutantScenarioTest`: the scenario was wrong, not the product.** "Re-run this mutant" stores its result as a
  subset run (CONTEXT.md, Re-run this mutant); for StrykerJS (`fileTarget`, no `mutantTarget`) it reruns the
  survivor's file. The scenario took the streamed test summary and an enabled Run button for the end of the run and
  usually asserted before the store, so it passed by luck; run 51130174284 asserted after it. The scenario now waits
  for the run to end and asserts one new subset entry beside an unchanged full run.
- **`-PintegrationIde=WS|RD`: licence from the environment.** `MUTATION_IT_LICENSE` names the developer's licence key
  file, which the test copies into the test IDE's config directory and never prints; Starter downloads the IDE unless
  `-PintegrationIdePath=<installed IDE>` names one.
- **2026-12-23 (owner): the local profile runs on WebStorm and Rider** ("all works"): the owner ran
  `-PintegrationIde=WS` and `RD` with their own licences, so Starter is shown to drive Rider.
- **2026-12-23 (owner): "an exit distinct from a test failure" is met by a distinct failing task.** Gradle exits 1
  for every failure; a missing licence fails `:ui:checkIntegrationIde` with a message naming the licence and
  `MUTATION_IT_LICENSE`, before any scenario starts, while a test failure fails `:ui:testUi` with "There were failing
  tests". No custom exit code.
- **2026-12-23 (owner): `testUi` steps time out at 20 minutes, the job at 35**, so a shard over the budget
  fails instead of passing unnoticed. The Starter IDE cache is keyed by OS and IDE release only: keyed by the build
  file's hash it stored a new 1.5 GB copy on every edit and filled the repository's 10 GB cache limit.
- **2026-12-24 (owner): the `testUi` budget is 20 minutes per step, not 15** (ADR 0007), equal to the step limit.
  With warm caches (run 51433626277) Windows with IDEA 2026.3.2 took 12.9-15.8 minutes per step (Linux 6.5-9.3,
  Windows with 2025.3 9.9-13.7); the owner chose the higher budget over a sixth shard, which costs four more jobs.

From Phase 6 (2026-12-23), decided by the owner:

- **Schema openness: the protocol schema is open, the config schema strict.** The protocol schema no longer closes
  `describe`, its `adapter`, `nameVersion` and the `listTargets` entries (ADR 0005: both sides ignore unknown
  fields). The config schema keeps `additionalProperties: false`, so a typo is an error and an older plugin refuses a
  newer config key (ADR 0006). Decision 19 says so.
- **`org.jetbrains.changelog` added** (confirmed again in this session, as the org rules ask).
- **Pages URL:** `https://rynasiewiczk.github.io/mutation-horde/schema/<name>/v1.json`, the repository's own Pages
  site served from `main`, root folder. **Owner action:** enable GitHub Pages for `main` / root before the first
  release, so the `$id` URLs resolve (Phase 6 Listing and Phase 7 check them). A root `.nojekyll` keeps Jekyll from
  processing the repository's Markdown, so one stray `{{` in a doc cannot fail the Pages build.
- **Contract major (review, 2026-12-23):** a published `schema/<name>/vN.json` is numbered apart from
  `protocolVersion` and `configVersion` (v1 covers 1 and 2 of both); any edit to a bundled schema, descriptions
  included, is published as the next major, and the plugin bundles the newest (ADR 0005, CONTEXT.md).
