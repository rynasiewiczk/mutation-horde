# Releasing Mutation Horde

How a plugin release is made. Every release after the first is "merge a release PR, push a tag"; the first
(1.0.0) is uploaded to the Marketplace by hand. The decisions behind this file are in the release track's spec
(`docs/conductor_tracks/release/horde_release_20261222/spec.md`, decisions 2-5, 16-18 and § Release process).

## Versions and channels

- Plain SemVer. **Major:** a protocol bump that drops N-1, or a config key removed. **Minor:** a feature, a new
  protocol or config version while N-1 stays supported, or a `sinceBuild` raise. **Patch:** fixes.
- The version comes from the tag (`-PreleaseTag`); `pluginVersion` in `ui/gradle.properties` is the next release
  and only names local builds (`x.y.z-dev.<shortsha>`, never uploaded).
- `vX.Y.Z` publishes to the Stable channel; `vX.Y.Z-beta.N` publishes **for real** to the custom `beta` channel (for a
  protocol bump, a new adapter or a major). A version is published once, to one channel; promotion is a new `vX.Y.Z`
  tag. Tags are never deleted or moved.
- Trunk-based: tags go on `main`. A `release/1.x` branch is cut from the last compatible tag only for a security fix
  after a `sinceBuild` raise.

## Release process

### 1. Release PR

On a branch from `main`:

1. Edit `CHANGELOG.md`'s `[Unreleased]` section. A draft from the conventional commits since the last tag
   (`git log --oneline vA.B.C..HEAD`) may seed it; edit it by hand. Fill the **Adapter contract** section (four lines:
   `- Protocol:`, `- Config:`, `- Report schema:`, `- Mutant ids:`, each `no change` or the change plus
   `Migration: ...`) and **Known issues** (`- None.` when there are none). A `sinceBuild` raise also gets a
   **Platform support** line (format in the changelog's preamble) and a one-line minimum-IDE note in the listing.
2. `./gradlew :ui:patchChangelog -PreleaseTag=vX.Y.Z` turns `[Unreleased]` into `[X.Y.Z] - <date>`.
3. Make sure `pluginVersion` in `ui/gradle.properties` is `X.Y.Z`. `main` always holds the version being prepared: the
   release PR sets it to the release's version, and the first commit after the tag sets it to the next planned one
   (the next patch unless a minor or major is planned).
4. `./gradlew test` (it runs `ChangelogRulesTest`) and `./gradlew :ui:buildPlugin -PreleaseTag=vX.Y.Z` (it fails
   when the section is missing or incomplete). On Windows PowerShell, quote it: `'-PreleaseTag=vX.Y.Z'`.
5. Open the PR titled "release X.Y.Z"; merge it when CI is green.

A beta needs no release PR: its tag renders `[Unreleased]` under an "X.Y.Z-beta.N (pre-release)" header and creates
no section. `[Unreleased]` still needs the Adapter contract and Known issues sections, or the beta build fails.

### 2. Candidate zip session

For each adapter changed since the last release, install the candidate zip (`./gradlew :ui:buildPlugin` on the merged
release commit, or the `plugin-zip` artifact of a dry run) and run one mutation run per changed adapter in a real
project, in one session. For 1.0.0 the dogfooding sign-off covers this; its zip SHA-256 is recorded in the spec's
§ Release candidate.

### 3. Tag and CI

```bash
git switch main && git pull
git tag vX.Y.Z            # or vX.Y.Z-beta.N
git push origin vX.Y.Z
```

The tag runs [`release.yml`](.github/workflows/release.yml): the tag must be on `main`; one zip is built; every
Verifier job (oldest and newest of every product, release `failureLevel`, structure warnings fail), the fast tier, the
adapter contract matrix (Windows, Linux, macOS arm64), the reproducible-listener check
([`bundled_listener_sha.py`](.github/scripts/bundled_listener_sha.py)) all run on it; `publish` needs every one of
them. `publish` signs the zip with the real certificate, verifies the signature, uploads it to the Marketplace and then
creates the GitHub release with the signed zip and its SHA-256. (The signing dry run with a throwaway certificate runs
only in the dry run below, never on a tag.)

- **Dry run:** run `release.yml` by hand (*Actions > release > Run workflow*) on a branch. It runs every gate, signs
  with a throwaway certificate and never publishes; it reads no secret. Its `tag` input defaults to
  `v<pluginVersion>`, which needs that version's changelog section; before the release PR is merged, dry-run a beta
  tag such as `vX.Y.Z-beta.0`.
- **After the tag:** on a branch from `main`, set `pluginVersion` to the next planned version (step 1.3).
- **1.0.0 only:** the tag runs every gate and attaches the signed zip to a **draft** GitHub release; `publishPlugin`
  is skipped (`FIRST_MANUAL_RELEASE` in `release.yml`). Upload that zip through the Marketplace UI, then publish the
  draft release. The automated publish path is first exercised by 1.0.1 (or a beta).

### 4. Checklist

Work through the [Checklist](#checklist) below for every release.

### 5. A held update

Marketplace moderation happens outside CI; a release is "released" when the upload succeeds. If moderation holds an
update, fix what it asks and release the next patch tag. Never delete or move a tag.

## Checklist

- [ ] **Dynamic-unload smoke** on IntelliJ IDEA 2025.3 and the newest release: start the IDE with the VM option
  `-Dide.plugins.snapshot.on.unload.fail=true`; install the release zip from disk without restarting; run one mutation
  run; disable the plugin without restarting (unload), then install it again. `idea.log` must have no `DynamicPlugins`
  "unload failed" line; with that option a failed unload also writes a memory snapshot next to the log.
- [ ] **smRunner-shim watch:** check for an open "smRunner watch" issue from [`weekly.yml`](.github/workflows/weekly.yml).
  The 263 IDEs reach `intellij.platform.smRunner` through the platform's soft implicit dependency. When that shim goes,
  raise `sinceBuild` to 262 or later, declare the module, and release it as a minor with a Platform support line.
- [ ] **PhpStorm exemption review:** the PhpStorm 263 Verifier job runs with
  `ui/verifier/phpstorm-263-ignored-problems.txt` (spec 11). If the weekly issue "PhpStorm 263 passes without the
  Verifier exemption" is open, or the YouTrack report recorded in the spec is fixed, delete the file and its job's
  exemption in the same release.
- [ ] **Token expiry reminder:** the Marketplace `PUBLISH_TOKEN` expires on: *(recorded at vendor setup, Phase 7)*. Rotate
  it yearly or on any suspicion: create a new token, update the `release` environment secret, revoke the old one.
- [ ] **Beta repository URL** (once, after 1.0.0): put the plugin's numeric Marketplace id (from its Marketplace page
  URL) into the README's Beta channel URL in place of `<plugin id>`.
- [ ] **Post-launch tag request** (once, after 1.0.0): email marketplace@jetbrains.com asking for the Java, Kotlin,
  Dart, JavaScript and TypeScript tags the Marketplace does not offer yet.

## Recovery

- **A rerun of `publish` fails at the Marketplace (duplicate version).** `publishPlugin` succeeded and `gh release
  create` failed, so the "Not published before" check passed on the rerun. Do not rerun again. Each attempt keeps its
  signed zip as artifact `plugin-zip-signed-<attempt>`; download the one of the attempt whose upload succeeded (the
  first attempt that got past "Publish to the Marketplace"; `gh run download <run-id> --name plugin-zip-signed-1`)
  and create the release by hand:
  `gh release create vX.Y.Z ui-X.Y.Z-signed.zip ui-X.Y.Z-signed.zip.sha256 --verify-tag --title vX.Y.Z --notes "Published to the JetBrains Marketplace (stable channel)."`
  (add `--prerelease` for a beta).
- **A gate fails on the tag.** Nothing was published. Fix on `main` and push the next patch tag; a transient failure
  (a download, a runner) may be rerun with `gh run rerun <run-id> --failed`.
- **Signing key or token lost or leaked.** Generate a new certificate and key (spec 17), update `CERTIFICATE_CHAIN`,
  `PRIVATE_KEY` and `PRIVATE_KEY_PASSWORD` in the `release` environment, revoke the old token and note it under
  **Security** in the next changelog section. There is no escrow.

## Where things are

| What | Where |
|---|---|
| Release workflow | [`release.yml`](.github/workflows/release.yml) |
| PR gates | [`ci.yml`](.github/workflows/ci.yml) |
| Weekly non-gating checks (newest EAPs, smRunner watch, tool canary) | [`weekly.yml`](.github/workflows/weekly.yml) |
| Nightly docs link check | [`links.yml`](.github/workflows/links.yml), [`check_links.py`](.github/scripts/check_links.py) |
| Changelog and its rules | `CHANGELOG.md`, `ChangelogRules` (core `release/`) |
| Published schemas (never changed once published) | `schema/protocol/v1.json`, `schema/config/v1.json`, [`check-published-schemas.sh`](.github/scripts/check-published-schemas.sh) |
| Signing and publishing configuration | `ui/build.gradle.kts` (`signing`, `publishing`, `-PpluginZip`) |
