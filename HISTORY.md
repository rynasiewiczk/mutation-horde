# Mutation testing history

Appended by `tool/mutation/run.sh`, one row per folder run. Score = (killed + timeout) /
(killed + survived + timeout). Commit gets `+dirty` when the folder had uncommitted changes.

| Date (UTC) | Folder | Nested | Commit | Tests | Mutants | Killed | Survived | Timeout | Errors | Score | Extra args | Outcome |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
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
