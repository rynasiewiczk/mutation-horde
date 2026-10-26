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
