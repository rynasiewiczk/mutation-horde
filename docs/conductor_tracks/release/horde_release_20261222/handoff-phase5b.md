# Handoff: release track Phase 5b (IDE integration tests), two tasks left to prove

Written 2026-12-23 for a fresh agent. Read [plan.md](plan.md) Phase 5b, [spec.md](spec.md) decision 22 and
§ Clarifications ("From Phase 5b" and the 2026-12-23 entries), and ADR 0007 first. `handoff.md` beside this file is
the older Phase 5 handoff (untracked, not this session's); it is out of date.

## Where things are

- Branch `ci/release-gates`, draft PR #3. Phase 5b commits: `5912ec93` (owner decisions), `acebf2ae` (Task 4 fix),
  `1bc59741` (Tasks 1-3: shards, IDEA newest, WS/RD profile), `583bb79b` (review findings), `0e7c25b1` (Windows trust
  fix, Audit wait, five shards), `5956fc42` (step timeouts 20/35), `12801a66` (cache key), `1109d1e1` (ticks 2, 5, 6),
  `3c44da5d` (shards rebalanced by Windows times), `9cfaf228` (tick 1). All pushed.
- Ticked: Tasks 1, 2, 5, 6. **Open: Task 3 (budget) and Task 4 (RerunMutant, 10 consecutive Linux runs).**
- Another session ("Horde extraction plan phase 5", find it with ListAgents) works on **Phase 6** on the same branch:
  it has local, **unpushed** commits (`60f68977`..`4d58a76a` at writing) and agreed not to push until the Task 4 rerun
  loop is done. It runs Gradle locally. Protocol: message it before editing `plan.md`/`spec.md` (it commits its
  Phase 6 edits there first) and before pushing; it leaves the `testUi`/`checkIntegrationIde` blocks of
  `ui/build.gradle.kts` and the `testui` job of `ci.yml` alone.

## Task 4: `RerunMutantScenarioTest`, 10 consecutive green Linux runs

- Cause and fix are done (`acebf2ae`, `583bb79b`): "Re-run this mutant" stores a subset run by design; the scenario
  raced that store. Passed locally twice.
- Counting: each Linux `testUi` shard-5 job (2025.3 and 2026.3.2; shard 5 holds RerunMutant) is one run. Green so far:
  run 51326528186 (2) + run 51333681741 attempt 1 (2) + reruns, **7 of 10 at writing**.
- A background script reruns one Linux shard-5 job of run 51333681741 per round (`gh run rerun --job`, which needs the
  run completed) until 10, stopping at the first failure:
  `C:\Users\rynas\AppData\Local\Temp\claude\s\552319767776\scratchpad\rerun5.sh <run> <count-so-far>`. If this session
  is gone, check the run's attempts with `gh run view 51333681741 --attempt <n> --json jobs` and rerun the remaining
  jobs by hand. The owner approved these reruns (2026-12-23).
- At 10: tick Task 4 (task record: the run ids and attempts), then tell the other session it may push.

## Task 3: `testUi` suite budget (15 minutes per testUi step, ADR 0007)

- Five shards (`ui/src/testUi/shards.properties`), balanced by Windows IDEA 2026.3.2 per-class times. Step limit 20
  minutes, job 35 (`ReleaseWorkflowTest` pins them), so an overrun fails.
- Run 51333681741 (all green, but **cold caches**: the IDE caches had just been deleted and the Gradle caches were
  evicted): Linux 7-10 min, Windows 2025.3 11-12, **Windows 2026.3.2 14.8-17.6** (setup and build 4.7-5.5 min before
  the first test, tests 9.4-12.4 including the IDE download).
- Next step: the first full CI run with warm caches (after the next push). If every testUi step is under 15 minutes,
  tick Task 3 with those times. If Windows 2026.3.2 still overruns, recommend to the owner a sixth shard (four more
  jobs) and ask; do not add it unasked.
- Per-class times come from the job logs (`gh api repos/{owner}/{repo}/actions/jobs/<id>/logs`, the STARTED/PASSED
  stamps); `gh run view --log` returned nothing for these jobs.

## Then

- When Tasks 3 and 4 are ticked, Phase 5b is done: summarise it and stop at the phase boundary for the owner
  (charter rule 5). Phase 6 belongs to the other session.

## Things to know

- The Starter IDE cache key is `starter-ide-<OS>-<release>-v1` (four entries, about 5.9 GB of the 10 GB repo limit).
  Never key it by a file hash again. The stale entries were deleted with the owner's OK.
- Windows runners use an 8.3 short temp path (`RUNNER~1`); IDEA 2026.3 asked "Trust and Open Project" until
  `IntegrationIde.newContext` trusted the real path too.
- Local profile: `-PintegrationIde=WS|RD` with `MUTATION_IT_LICENSE` (path to the key file; never print or read it).
  The owner ran both; a missing licence fails `:ui:checkIntegrationIde` (Gradle exits 1, accepted by the owner).
  Auto-discovery of the key from installed IDEs was offered and not chosen (org rule on copying credential files).
- PowerShell: quote `-P` values with dots, e.g. `'-PtestUiIdeVersion=2026.3.2'`.
- Commits end with `Co-Authored-By: ...` then `AI-Assisted: Claude`. Never force-push.
