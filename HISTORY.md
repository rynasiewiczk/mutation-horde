# Mutation testing history

Appended by `tool/mutation/run.sh`, one row per folder run. Score = (killed + timeout) /
(killed + survived + noCoverage + timeout). Ignored counts in Mutants but not in the score. Commit gets `+dirty` when the folder had uncommitted changes.
Semantics change: from the run that adds the NoCoverage column, a mutant on a line no selected test executes is reported NoCoverage (never applied) instead of Survived. Survived now excludes NoCoverage, and the score still counts it, so a run's Survived is not comparable with earlier rows'.


Untrusted runs: rows recorded by commits from 238ea06 through e71f08ba (before the fix that keeps the json reporter) split Killed and RuntimeError wrongly for Dart folders, because dart_mutant's `--reporter=compact` overrode the shim's json reporter. Do not compare their Killed, Errors or Score with later rows.

Semantics change: from commit 997847bb, a Dart mutant that dart_mutant reports Killed but no shim event matched is RuntimeError ("no live result") instead of Killed, so Killed can drop and Errors rise against earlier rows. Dart Killed mutants now carry `killedBy` (the failing tests) and no `coveredBy`.

Semantics change (capability parity, 2026-11-22): `baselineRuns` is read only by an adapter declaring the `baselineRuns` capability, so only PIT and Stryker.NET workspaces that set it explicitly read Outdated once after the upgrade (its fingerprint key is gone); there is no migration, unlike Mutant key `v1`. dart_mutant fingerprints are unchanged. In an Audit run a Timeout now counts as detected ("(timed out) no longer needed"). A malformed `mutation-ignore.json` now makes a dart_mutant run Partial instead of scoring it without the ignores. Stryker.NET: once its phases land, the user's `mutate` `!` patterns and merged keys (`coverage-analysis`, `mutation-level`, ...) are honoured and change existing scores and denominators.

Semantics change (flaky parity, 2026-11-29): a PIT run whose suite is red now ends Partial (exit 4) instead of an adapter error, and a Stryker.NET run whose initial test run is red is Partial instead of scored. The PIT descriptors' `run` and `prepare` changed (launcher), and both are in the fingerprint, so a PIT workspace that adopts the new descriptor reads Outdated once.

Semantics change (reuse parity, 2026-11-29): history entries now store one closure digest per file (`closureDigests`, `closureVersion` `d1`) instead of a hash map per file, so every adapter's first `--reuse` run after the upgrade tests everything once (an entry in another closure version is never a reuse source); an older plugin or CLI skips such an entry (it does not read unknown fields), as if the run had no history. The PIT and Stryker.NET descriptors also list their build and dependency files as `tests.manifests` (`pom.xml`, `build.gradle*`, `*.csproj`, `Directory.Packages.props`, lock files, `global.json`, ...), so a workspace that adopts the new descriptor reads Outdated once, and an edit to one of those files marks its targets Outdated afterwards.

Semantics change (testFiles, 2026-12-01): the PIT listener (1.1.2) lists a test under the module whose build produced its class (deepest module containing the class's location) instead of the module under mutation, and leaves it unlisted when that is not exactly one file; `testFiles` reflects the workspace at test discovery, not at `runEnd`. Learned mapping (plugin 0.12.2): a run whose `testFiles` is empty or partial no longer erases earlier learned links of a source whose ids did not all resolve, and the "skipped N id(s)" note appears only when the report does not say `testFilesIncomplete`.

Semantics change (reuse tests, 2026-11-29): every file's closure is now seeded with every test the run uses, and its digest covers that seed list (`closureVersion` `d2`), so every adapter's first `--reuse` run after the upgrade tests everything once. Reuse no longer checks killing tests on their own: on a run of several files an edit to any test the run uses, or to any source those tests import (including the other target files), retests every file, and on an unrestricted run that is any test edit; a PIT run now reuses files with Killed mutants. An adapter without `testSelection` now records every discovered test (provenance `ALL`) for a restricted run too, so its Outdated badge reacts to any test edit (all shipped descriptors declare `testSelection`).

Protocol change (flaky parity, 2026-11-28): dart_mutant now sends a `flakyTests` event naming its flaky tests. It still sends the `flaky test: <name>` warning lines for one release, then drops them; the controller reads both and counts a name once. No score or status changes.
History entries now carry `flakyTests`; an older plugin or CLI reading a history directory written after this change skips those entries (unknown property), so upgrade them together.

Semantics change (run preparation, 2026-12-03): both front-ends now prepare a run the same way (`RunPreparation`). A full, unsampled, non-audit, non-partial run whose tests the user did not narrow stores closures on the CLI as well as in the IDE, so a later `--reuse` run has data; the CLI protects every source file for a non-path target (as the IDE did) and rejects a non-path target the adapter does not accept; a Diff run is stored with its fingerprint on both, marked subset/diff, never a reuse source. Rows from before this are unchanged.

Semantics change (Stryker.NET parity, 2026-11-28): the adapter now merges the user's `stryker-config.json` (an allowlist: `ignore-methods`, `ignore-mutations`, `mutation-level`, `additional-timeout`, `coverage-analysis`, `solution`, `configuration`, `baseline.*`, `test-case-filter` combined with the run's own, and the `!` patterns of `mutate`) and honours `mutation-ignore.json`. A workspace with such a file now mutates fewer or different mutants and runs with other timeouts, so its scores can differ from earlier rows of the same folder; the fingerprint changes with those inputs, so earlier results read Outdated rather than reused.

| Date (UTC) | Folder | Nested | Commit | Tests | Mutants | Killed | Survived | Timeout | Ignored | Errors | Score | Extra args | Outcome | Shards | Wall (s) | Timeout (s) | Sample | NoCoverage |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 2026-10-26 15:35 | `lib/account` | yes | 613a6a4 | 4 | 0 | 0 | 0 | 0 | 0 | - | - | failed:  |
| 2026-10-26 20:44 | `lib/account` | yes | bdad2f5+dirty | 4 | 0 | 0 | 0 | 0 | 0 | - | - | failed:  |
| 2026-10-26 20:47 | `lib/account` | yes | bdad2f5+dirty | 4 | 0 | 0 | 0 | 0 | 0 | - | --sample 10 | failed:  |
| 2026-10-26 20:53 | `lib/app` | yes | bdad2f5 | 3 | 0 | 0 | 0 | 0 | 0 | - | --sample 20 | failed:  |
| 2026-10-26 21:05 | `lib/account` | yes | bdad2f5+dirty | 4 | 50 | 40 | 10 | 0 | 0 | 80% | --sample 50 | ok |
| 2026-10-26 21:16 | `lib/account/account_screen.dart` | no | 391f36b | 4 | 0 | 0 | 0 | 0 | 0 | - | --sample 30 | failed: Failed to run dart test |
| 2026-10-26 21:23 | `lib/account/account_screen.dart` | no | 391f36b | 4 | 0 | 0 | 0 | 0 | 0 | - | --sample 30 | failed:  |
| 2026-10-26 21:29 | `lib/account` | yes | 391f36b+dirty | 4 | 0 | 0 | 0 | 0 | 0 | - | --sample 50 | failed:  |
| 2026-10-26 21:29 | `lib/account` | yes | 391f36b+dirty | 4 | 0 | 0 | 0 | 0 | 0 | - | --sample 30 | failed:  |
| 2026-10-26 21:36 | `lib/account` | yes | 3acfd19 | 4 | 30 | 30 | 0 | 0 | 0 | 100% | --sample 30 | ok |
| 2026-10-26 21:55 | `lib/app/app_navigation.dart` | no | 3acfd19 | 3 | 4 | 0 | 4 | 0 | 0 | 0% | --sample 30 | ok |
| 2026-10-26 22:21 | `lib/app/home_navigation.dart` | no | 3acfd19 | 3 | 0 | 0 | 0 | 0 | 0 | - | --sample 30 | failed:Baseline test suite failed on unmutated code. Mutation results would be meaningless (every mutant would look killed). Fix the failing tests first. |
| 2026-10-31 17:31 | `lib/navigation/compass_math.dart` | yes | 739a950 | 170 | 0 | 0 | 0 | 0 | 0 | - | - | failed:no report |
| 2026-10-31 17:49 | `lib/navigation/compass_math.dart` | yes | d85ae11 | 1 | 0 | 0 | 0 | 0 | 0 | - | - | failed:no report |
| 2026-10-31 18:38 | `lib/navigation/compass_math.dart` | yes | 5864e9c | 1 | 0 | 0 | 0 | 0 | 0 | - | - | failed:no report |
| 2026-10-31 19:07 | `lib/navigation/compass_math.dart` | yes | 1d72cb7 | 1 | 33 | 26 | 5 | 0 | 2 | 83% | - | ok |
| 2026-10-31 19:14 | `lib/navigation/compass_math.dart` | yes | 1d72cb7+dirty | 1 | 33 | 26 | 5 | 0 | 2 | 83% | - | ok |
| 2026-11-01 07:38 | `lib/navigation/compass_math.dart` | yes | 2cdbe0d+dirty | 1 | 33 | 26 | 5 | 0 | 2 | 83% | - | ok |
| 2026-11-01 08:02 | `lib/navigation` | yes | 5b600f4+dirty | 3 | 125 | 34 | 67 | 1 | 23 | 34% | - | ok |
| 2026-11-01 11:18 | `lib/app/app_navigation.dart` | yes | 5b600f4 | 170 | 0 | 0 | 0 | 0 | 0 | - | - | failed:no report |
| 2026-11-01 11:27 | `lib/navigation/external_maps_uris.dart` | yes | 5b600f4 | 1 | 0 | 0 | 0 | 0 | 0 | - | - | failed:no report |
| 2026-11-01 11:52 | `lib/navigation` | yes | ed1798c+dirty | 3 | 125 | 34 | 67 | 1 | 23 | 34% | - | ok |
| 2026-11-01 16:12 | `lib/navigation/external_maps_uris.dart` | yes | e1e38b1 | 1 | 0 | 0 | 0 | 0 | 0 | - | - | failed:no report |
| 2026-11-04 21:29 | `lib/account/account_screen.dart` | yes | 362203c | 1 | 74 | 65 | 3 | 0 | 6 | 95% | - | ok | 1 | 1346 |
| 2026-11-04 22:07 | `lib/navigation/external_maps_uris.dart` | yes | 362203c | 1 | 0 | 0 | 0 | 0 | 0 | - | - | ok | 1 | 65 |
| 2026-11-06 21:53 | `lib/authoring/capture_reference_screen.dart` | yes | 97f71e6 | 1 | 11 | 1 | 10 | 0 | 0 | 9% | - | ok | 2 | 331 |
| 2026-11-06 22:23 | `lib/authoring/capture_reference_screen.dart` | yes | fdce1bd | 1 | 11 | 11 | 0 | 0 | 0 | 100% | - | ok | 2 | 387 |
| 2026-11-06 22:40 | `lib/authoring/city_id.dart` | yes | fdce1bd | 1 | 11 | 10 | 1 | 0 | 0 | 90% | - | ok | 2 | 173 |
| 2026-11-07 12:30 | `lib/account/account_screen.dart` | yes | 2f07ebd0 | 1 | 74 | 65 | 3 | 0 | 6 | 95% | - | ok | 2 | 1157 |
| 2026-11-08 12:12 | `lib/camera/camera_optics.dart` | yes | e262f4c5 | 1 | 29 | 14 | 11 | 0 | 4 | 56% | - | ok | 2 | 384 |
| 2026-11-08 22:39 | `lib/camera/capture_lock.dart` | yes | e3d32ba8 | 1 | 3 | 3 | 0 | 0 | 0 | 100% | - | ok | 2 | 144 |
| 2026-11-08 22:45 | `lib/camera/camera_optics_source.dart` | yes | 084ad364 | 1 | 21 | 13 | 2 | 0 | 6 | 86% | - | ok | 2 | 259 |
| 2026-11-09 07:50 | `lib/camera/camera_optics.dart` | yes | 6938caca | 1 | 29 | 24 | 1 | 0 | 4 | 96% | - | ok | 2 | 320 |
| 2026-11-09 08:45 | `lib/camera/camera_optics_source.dart` | yes | 6938caca | 1 | 21 | 15 | 0 | 0 | 6 | 100% | - | ok | 2 | 263 |
| 2026-11-09 08:57 | `lib/cloud/firebase_auth_backend.dart` | yes | 6938caca | 1 | 42 | 2 | 21 | 0 | 19 | 8% | - | ok | 2 | 355 |
| 2026-11-09 09:44 | `lib/account/account_screen.dart` | yes | 6938caca | 1 | 74 | 68 | 0 | 0 | 6 | 100% | - | ok | 2 | 1271 |
| 2026-11-09 09:59 | `lib/authoring/city_id.dart` | yes | 6938caca+dirty | 1 | 11 | 11 | 0 | 0 | 0 | 100% | - | ok | 2 | 187 |
| 2026-11-09 10:25 | `lib/authoring/city_picker_field.dart` | yes | 50ea03b4 | 1 | 94 | 39 | 43 | 0 | 12 | 47% | - | ok | 2 | 1188 |
| 2026-11-09 10:36 | `lib/design` | yes | 50ea03b4 | 2 | 6 | 5 | 1 | 0 | 0 | 83% | - | ok | 2 | 135 |
| 2026-11-09 10:54 | `lib/authoring/coordinate_parse.dart` | yes | e5c7e134 | 1 | 16 | 9 | 4 | 0 | 3 | 69% | - | ok | 2 | 215 |
| 2026-11-09 10:58 | `lib/authoring/create_viewpoint_flow_screen.dart` | yes | 57b8c585 | 1 | 0 | 0 | 0 | 0 | 0 | - | - | failed:shards: ShardLockException: shard root C:/Users/alice/PyCharmMiscProject/.git is locked by pid 6356 (another mutation run); wait for it to finish or cancel it | 2 | 0 |
| 2026-11-09 11:26 | `lib/authoring/city_picker_field.dart` | yes | 12846958 | 1 | 96 | 69 | 13 | 2 | 12 | 84% | - | ok | 1 | 1744 |
| 2026-11-09 12:18 | `lib/authoring/city_picker_field.dart` | yes | 48dcb79b | 1 | 91 | 71 | 5 | 3 | 12 | 93% | - | ok | 1 | 1740 |
| 2026-11-09 12:56 | `lib/authoring/city_picker_field.dart` | yes | ef0023c3 | 1 | 91 | 72 | 5 | 2 | 12 | 93% | - | ok | 2 | 1703 |
| 2026-11-09 13:14 | `lib/authoring/create_viewpoint_flow_screen.dart` | yes | ef0023c3 | 1 | 68 | 4 | 62 | 0 | 2 | 6% | - | ok | 2 | 859 |
| 2026-11-09 13:49 | `lib/authoring/edge_tuning_screen.dart` | yes | ef0023c3 | 1 | 57 | 13 | 25 | 10 | 9 | 47% | - | ok | 2 | 1740 |
| 2026-11-09 17:32 | `lib/authoring/edit_viewpoint_screen.dart` | yes | ef0023c3 | 1 | 205 | 67 | 100 | 8 | 30 | 42% | - | ok | 2 | 12764 |
| 2026-11-15 10:24 | `lib/cloud/firebase_auth_backend.dart` | yes | 2d7b29ff | 1 | 30 | 11 | 1 | 0 | 0 | 18 | 91% | - | ok | 2 | 375 | 160 | - |
| 2026-11-15 10:41 | `lib/cloud/firebase_auth_backend.dart` | yes | ac1e2a06 | 1 | 30 | 11 | 1 | 0 | 0 | 18 | 91% | - | ok | 2 | 487 | 160 | - |
| 2026-11-15 11:07 | `lib/cloud/firebase_auth_backend.dart` | yes | ac1e2a06+dirty | 1 | 28 | 11 | 0 | 0 | 0 | 17 | 100% | - | ok | 2 | 414 | 160 | - |
| 2026-11-15 11:43 | `lib/design/tour_timeline_style.dart` | yes | a9318e93 | 1 | 1 | 1 | 0 | 0 | 0 | 0 | 100% | - | ok | 2 | 123 | 160 | - |
| 2026-11-15 12:05 | `lib/authoring/add_city_dialog.dart` | yes | acf32d80 | 1 | 33 | 33 | 0 | 0 | 0 | 0 | 100% | - | ok | 2 | 658 | 160 | - |
| 2026-11-15 14:03 | `lib/design/status_pill.dart` | yes | acf32d80 | 1 | 5 | 5 | 0 | 0 | 0 | 0 | 100% | - | ok | 2 | 152 | 160 | - |
| 2026-11-15 14:16 | `lib/authoring/city_catalogue.dart` | yes | 9b062bd1 | 1 | 8 | 4 | 0 | 0 | 0 | 4 | 100% | - | ok | 2 | 199 | 160 | - |
| 2026-11-15 14:45 | `lib/app/app_navigation.dart` | yes | 9b062bd1 | 1 | 4 | 4 | 0 | 0 | 0 | 0 | 100% | - | ok | 2 | 213 | 160 | - |
| 2026-11-15 15:20 | `lib/authoring/city_picker_field.dart` | yes | d9069173 | 1 | 50 | 39 | 0 | 2 | 1 | 8 | 100% | - | ok | 2 | 927 | 160 | - |
| 2026-11-15 21:12 | `lib/authoring/city_picker_field.dart` | yes | d0bfcaa0 | 1 | 50 | 39 | 0 | 2 | 1 | 8 | 100% | - | ok | 2 | 1188 | 160 | - |
| 2026-11-15 21:37 | `lib/authoring/coordinate_parse.dart` | yes | 76c76dc5 | 1 | 16 | 13 | 0 | 0 | 0 | 3 | 100% | - | ok | 2 | 314 | 160 | - |
| 2026-11-18 06:41 | `lib/location` | yes | 1738a973 | 53 | 0 | 0 | 0 | 0 | 0 | 0 | - | - | failed:5 files | 2 | 452 | 160 | - | 0 |
| 2026-11-22 11:12 | `lib/account` | yes | 50556caa | 5 | 74 | 68 | 0 | 0 | 0 | 6 | 100% | - | ok | 2 | 1745 | 160 | - | 0 |
| 2026-11-28 13:59 | `lib/camera/camera_optics.dart` | yes | 619bcf67 | 27 | 0 | 0 | 0 | 0 | 0 | 0 | - | - | failed:1 files | 2 | 485 | 160 | - | 0 |

Semantics change (unmutated-run cases, 2026-12-03): dart_mutant now words a crashed run "Unmutated test run N crashed ..." (was "baseline run N"), names failing tests and reports every-run-crashed when one usable run remains, and PIT (listener 1.1.3) and Stryker.NET warn "Unmutated test run N wrote no readable test report; flaky test detection is off" instead of failing on a missing report. Plugin 0.12.7.
