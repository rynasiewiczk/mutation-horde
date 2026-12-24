# Handoff: release track Phase 5 (CI and release gates), all tasks implemented, waiting for a green PR

Written 2026-12-22 for a fresh agent. Read [plan.md](plan.md) Phase 5 and [spec.md](spec.md) decisions 2-4, 7-20 and
§ Clarifications first. The charter's "stop at the phase boundary" applies: Phase 5 ends when PR #3 is green and the
owner has confirmed; do not start Phase 5b or 6.

## Where things are

- Branch `ci/release-gates` (from `chore/finish-extraction`, whose draft PR #1 is not merged into `main`). Draft PR
  **#3** (base `chore/finish-extraction`). Everything is committed and pushed up to `d2a0b431`; the working tree is
  clean except this file (untracked: commit it or delete it, ask the owner).
- Phase 5 commits, in order: `b0af577f` (Task 1), `959a6e43` + `fddd8dac` (Task 2), `cb0c5429` (Task 3),
  `1143f736` (Task 4), `651aa698` (Task 6), `c94b0b07` (Task 5), `4e81a95f` (Task 7), `8473c041` (Task 8),
  `59629051` (clarifications), `3a2c04a0`..`6346cb3d` (Task 9, review fixes; split over six commits), then
  `395bb0b6`, `ce76b0eb`, `0f0c24ad` (CI fixes from the other session, see below), `954aaa7b` (owner decisions:
  SDK 10, fast tier in the release, first-party link check), `d2a0b431` (Stryker.NET adapter 1.2.0 on net10.0).
- Ticked in plan.md: Tasks 1 and 3. **Not ticked: 2, 4, 5, 6, 7, 8, 9.** Tick 2, 4 and 9 when PR #3 is green;
  5-8 are implemented and verified locally (see each commit's "Verified" section), tick them with the owner's OK.
  Task 6 also needs the owner's YouTrack link before it can be ticked.

## CI on PR #3 (run 51172555585 on `d2a0b431`, as of writing)

- Pass: all four Verifier jobs, the NOT_DYNAMIC fixture gate, gradle test (both OS), StrykerJS (both OS), dart test,
  Python, published schemas, changed paths, Linux contract (17 tests run, describe versions as expected).
- **Linux testUi failed for a transient reason:** plugins.gradle.org did not serve the Kotlin 2.2.0 POMs ("Could not
  parse POM ... kotlin-gradle-plugin-2.2.0") 33 s into the build. Rerun the job; it is not a code failure.
- Pending at writing: Windows contract and Windows testUi. The Windows contract job is the **first run with .NET
  SDK 10 alone** (this machine also has the .NET 8 runtime, so locally it was not provable); if a Stryker.NET test
  fails there with a missing `Microsoft.NETCore.App 8.0` runtime, something still targets net8.0 (only the `Multi`
  fixture project should, and it is only built).
- Windows testUi timed out at the 40-minute step limit in 2 of the last 3 runs with every test that ran passing:
  slow runners, not code. That is the first next step below.

## Next steps

1. **Raise the testUi step limit to 60 minutes (owner decision, 2026-12-22).** In `.github/workflows/ci.yml`, job
   `testui`: the two run steps ("Run testUi (Linux, virtual display)" and "Run testUi (Windows)") have
   `timeout-minutes: 40`; set both to 60. The job itself has `timeout-minutes: 45`, which would cut the step off
   first: raise it to 75 (60 for the step plus setup, the IDE cache and the log upload). Record it in the plan's
   Phase 5b task "`testUi` suite budget" (a note, like the Windows timeout note already there). ADR 0007 states only
   the 15-minute suite budget ("Not met yet", line 48), not the CI step limit, so it needs no change; the budget
   task itself stays open. Commit as its own
   `ci:` commit with the task record in the body.
2. Push; rerun failed jobs (`gh run rerun <run-id> --failed`) when a failure is a download or runner problem.
3. When PR #3 is green: tick Tasks 2, 4 and 9 in plan.md (one `conductor(release):` commit), and report to the owner.
4. Stop at the phase boundary for the owner's confirmation.

## Decided by the owner on 2026-12-22 (all in spec § Clarifications)

- .NET SDK 10 only: the Stryker.NET adapter targets net10.0 (version 1.2.0), and so do its fixtures and
  `validation/dotnet`; the wizard's dotnet prerequisite asks for SDK 10+; CI installs SDK 10.0.x alone
  (`.github/actions/contract-tools` default; `ReleaseWorkflowTest` guards it).
- The release workflow reruns the fast tier: job `test` in `release.yml`, needed by `publish`.
- The nightly link check is first-party: `.github/scripts/check_links.py` (standard library) run by `links.yml`;
  lychee is not used. Org rules: ask before adding any dependency.
- testUi step limit 60 minutes (next step 1, not yet done).

## Owner actions still open

- File the YouTrack MP report (Plugin Verifier) for PS 263 and record its link in spec § Clarifications.
- Decide whether the PS-2026.3.2 Verifier job (no exemption) may fail a release until a smoke test of that build.
- Create the `release` environment restricted to `v*` tags (Phase 7 sets its secrets).
- Whether to trigger `release.yml` by `workflow_dispatch` on the branch for a dry run (many jobs; owner's call).

## Things to know

- **Another Claude session works on this branch** ("Horde extraction plan phase 5"; find it with ListAgents). It
  watches PR #3 CI and fixes failures. Earlier it committed this session's uncommitted work from the shared working
  tree. Agreed protocol: whoever edits tells the other first; it asks before committing; neither runs Gradle while
  the other's build runs (two builds in this project break each other's outputs). Message it before you start.
- Gradle on Windows: wrap `-P` values containing commas in quotes in PowerShell (`'-PcontractAdapters=pit,dart_mutant'`).
  A "Could not write XML test results" error is a file lock; rerun.
- Local contract runs: `./gradlew :core:adapterContractTest :ui:adapterContractTest '-PcontractAdapters=<families>'
  -PrequireTools=true '-PexpectToolVersions=<tool>=<v>,...'`, then
  `python .github/scripts/check_contract_results.py --executed <n> --describe <tool>=<v>` for the counts.
- Known flake, not touched: `adapters/dart_mutant/test/shard_lock_test.dart:74` ("pid not yet written"); worth an
  issue. Phase 5b has a task for the intermittent `RerunMutantScenarioTest` second stored report.
- Commits end with `Co-Authored-By: ...` then `AI-Assisted: Claude` as the last line. Never force-push.
