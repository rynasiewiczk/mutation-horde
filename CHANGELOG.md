# Changelog

All notable changes to the Mutation Horde plugin. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/)
and the versions follow [Semantic Versioning](https://semver.org/) as [RELEASING.md](RELEASING.md) applies it.

How this file is kept (release spec 18):

- Entries are written by hand. A draft generated from the conventional commits may seed a release's entries; it is
  edited, never published raw.
- The release PR runs `./gradlew :ui:patchChangelog -PreleaseTag=vX.Y.Z`, which turns `[Unreleased]` into the version's
  section. CI only reads this file: the release build renders the tag's section into the plugin's `<change-notes>` and
  fails when the section is missing or breaks the rules below. A `vX.Y.Z-beta.N` tag renders `[Unreleased]` under a
  pre-release header and creates no section.
- Every release section has an **Adapter contract** section of exactly these four lines, each `no change` or the
  change followed by `Migration: <what an adapter author or user does>`:
  `- Protocol:`, `- Config:`, `- Report schema:`, `- Mutant ids:`. Deprecations follow the N/N-1 window of ADR 0005:
  announced here in a minor release, with a run-time warning naming the removal version.
- Every release section has a **Known issues** section (`- None.` when there are none).
- A `sinceBuild` raise is announced in a **Platform support** section, one line per change:
  `- Minimum IDE is now <year.release> (build <NNN>); <x.y.z> is the last release for <year.release> (build <NNN>).`
  A leaked or lost signing key or token is noted under **Security**.

`ChangelogRulesTest` checks every released section; the release build checks the one it renders.

## [Unreleased]

### Added

- Mutation testing in IntelliJ-based IDEs 2025.3 and newer through four bundled adapters: PIT (Java and Kotlin, Gradle
  and Maven), dart_mutant (Dart and Flutter), Stryker.NET (C#) and StrykerJS (JavaScript and TypeScript).
- Configuration wizard (**Tools > Set Up Mutation Testing...**): detects workspaces, checks prerequisites, extracts the
  chosen adapter and writes `.mutation-controller.json`.
- Run-window results, live for PIT, dart_mutant and StrykerJS and at the end of the run for Stryker.NET, with Open
  Test and Copy as Prompt.
- Survivors highlighted in the editor.
- Mutation Explorer tool window: score per folder and the change since the previous run.
- **Tools > Open Mutation Report...** opens a Stryker JSON report, such as one from CI, as a run.
- Adapter protocol for third-party adapters, with its schemas published per contract major.

### Adapter contract

- Protocol: `protocolVersion` 2 (1 still accepted), schema published as contract major v1 (`schema/protocol/v1.json`). Migration: none, first public release.
- Config: `configVersion` 2 (1 still accepted), schema published as contract major v1 (`schema/config/v1.json`). Migration: none, first public release.
- Report schema: mutation-testing-report-schema 3.9.0 (schemaVersion 1 and 2). Migration: none, first public release.
- Mutant ids: no change

### Known issues

- Open controller gaps are listed in [docs/known-issues.md](https://github.com/rynasiewiczk/mutation-horde/blob/main/docs/known-issues.md).
