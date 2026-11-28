# Mutation controller: roadmap

The implementation order for the tracks that came out of the `mutation-expert` gap review of
2026-11-15. Item IDs (1.1, 2.4, …) refer to that review and are repeated in each track's
`spec.md`. Ideas that have no track yet live in [IDEAS.md](IDEAS.md).

When a track finishes, tick it in Status below. The track's close has already moved its directory to `docs/conductor_tracks_completed/`; if a link here still points at `docs/conductor_tracks/`, repoint it.

## Order

```
1 dartfidelity ──► 2 runsemantics ──► 3 ci ──► 4 incremental
      │
      ├──────────► 5 mutantloop
      ├──────────► 6 robustness
      └──────────► 7 reviewfollowups (after 2, 3, 5, 6)
```

| Step | Track | Items | Starts after | Why this position |
|---|---|---|---|---|
| 1 | [`mobile_mutationdartfidelity_20261115`](../../docs/conductor_tracks_completed/mutation-controller/mobile_mutationdartfidelity_20261115/spec.md) | 1.1, 1.2, 1.3, 1.6, 1.8 | none | Every Dart score and survivor list is unreliable until it lands; all later Dart work builds on it |
| 2 | [`mobile_mutationrunsemantics_20261115`](../../docs/conductor_tracks_completed/mutation-controller/mobile_mutationrunsemantics_20261115/spec.md) | 1.4, 1.5, 1.7 | 1 | The stable mutant key and "newly survived" are what 3 (ratchet) and 4 (reuse) compare against |
| 3 | [`mobile_mutationci_20261115`](../../docs/conductor_tracks_completed/mutation-controller/mobile_mutationci_20261115/spec.md) | 3.1, 3.3, 3.4 | 2 | Ratchet gating needs the stable key; diff mode in 4 is only useful once CI can gate on it |
| 4 | [`mobile_mutationincremental_20261115`](../../docs/conductor_tracks_completed/mutation-controller/mobile_mutationincremental_20261115/spec.md) | 2.2, 2.3, 3.2 | 2, 3 | Reuse keys on the stable mutant key; diff/PR mode is run from the CI front-end |
| 5 | [`mobile_mutationmutantloop_20261115`](../../docs/conductor_tracks_completed/mutation-controller/mobile_mutationmutantloop_20261115/spec.md) | 2.1, 2.6, 2.7 | 1 | Re-running one Dart mutant is only meaningful once Dart classification and test selection are right |
| 6 | [`mobile_mutationrobustness_20261115`](../../docs/conductor_tracks_completed/mutation-controller/mobile_mutationrobustness_20261115/spec.md) | 2.4, 2.5 | 1 | Independent of 2–5; can run in parallel with any of them |
| 7 | [`mobile_mutationreviewfollowups_20261121`](../../docs/conductor_tracks_completed/mutation-controller/mobile_mutationreviewfollowups_20261121/spec.md) | review findings B1, M1–M7, m1–m10 | 2, 3, 5, 6 | Fixes what the 2026-11-21 roadmap review found in the code those tracks shipped: the partial-run contract, Dart per-test killedBy, ratchet comparability, diff mode for test-only changes |

Default sequence for a single developer: **1 → 2 → 3 → 4 → 5 → 6 → 7**. Tracks 5 and 6 may be pulled
forward to run in parallel with 2–4 once track 1 is done; nothing in 2–4 depends on them.

## How each track runs (orchestrated flow)

Every track here declares `**Flow:** orchestrated` and runs from one prompt with the
`conductor-track` skill ("run track `mobile_mutation<name>_20261115`"). See "Two flows" in
`conductor/workflow.md` and ADR 0028.

- **Start a track only when the tracks in "Starts after" are done** (their directories moved to
  `docs/conductor_tracks_completed/`). `Depends-on:` only orders tasks inside one plan, so this
  cross-track order is enforced by you, not the audit.
- **Pre-begin answers:** each plan's `Human:` lines are its decisions (key format, CLI packaging,
  vendored HTML bundle, reuse default, flaky-kill handling) and its manual IDE checks. Answer them
  at pre-begin; the coordinator never asks mid-phase.
- **Spikes halt on surprises.** Verification tasks record results in the spec's "Verification
  results" section; if a result contradicts the plan, the task halts with `deviation`. Answer it,
  then resume with `conductor-track` (rerunning the skill is the resume).
- **Reviews are tasks.** Phase 0 of every plan is a `mutation-expert` review of spec + plan; each
  later phase ends with a `mutation-expert` review-and-fix task (default fix scope: bugs, ADR
  conflicts, clarity); the last task is `mutation-plugin-reviewer` on the whole track diff.
- **New terms go into [CONTEXT.md](CONTEXT.md)** in the track's docs task. **ADRs:** track 1 amends
  ADR 0027; tracks 3 and 4 each add one in Phase 0.

| Track | Phases | Tasks | Human items |
|---|---|---|---|
| 1 dartfidelity | 5 | 16 | review scope; IDE check Tests > 1 |
| 2 runsemantics | 3 | 11 | key format; history migration; IDE check "newly survived" |
| 3 ci | 4 | 13 | CLI packaging; vendored HTML bundle (new dependency); offline HTML check |
| 4 incremental | 4 | 15 | reuse default on/off; IDE check diff run |
| 5 mutantloop | 3 | 12 | UX review; IDE check single-mutant loop |
| 6 robustness | 3 | 11 | flaky-kill handling; flaky fixture check |
| 7 reviewfollowups | 5 | see its plan | Phase 0 defaults; baselineRuns measurement; manual IDE check |

The spending cap is proposed at pre-begin from `conductor/estimates.md`; these are app/adapter
tasks, so expect the by-trait override above the sandbox constants.

## Status

- [x] 1 `mobile_mutationdartfidelity_20261115`
- [x] 2 `mobile_mutationrunsemantics_20261115`
- [x] 3 `mobile_mutationci_20261115`
- [x] 4 `mobile_mutationincremental_20261115`
- [x] 5 `mobile_mutationmutantloop_20261115`
- [x] 6 `mobile_mutationrobustness_20261115`
- [ ] 7 `mobile_mutationreviewfollowups_20261121`
