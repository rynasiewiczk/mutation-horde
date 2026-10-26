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
