---
status: accepted
---

# Partial runs in the controller protocol and ratchet comparability

## Context

ADR 0001 excludes a run without `runFinished` from scores and history. ADR 0002 defines exit 4 as "incomplete
run" and exit 6 as "no baseline to compare against". Neither says what makes a run partial when the adapter does
write `runFinished`, or when a baseline is comparable. Both gaps let CI pass a broken run: a red baseline can
produce a `runFinished` with an empty `files` map that a diff run then passes, and a ratchet that compares only the
keys both runs share passes silently on zero overlap.

## Decision

### Partial runs

- `runFinished` carries `partial` (boolean, default false) and `partialReason` (string, printed in the CI log when
  `partial` is true). These fields are protocol version 2; version 1 adapters remain supported (ADR 0005).
- A run is partial when any of these holds:
  1. it has no `runFinished`;
  2. its `runFinished` has `partial: true`;
  3. the adapter exits non-zero after `runFinished` and the event carries no `partial` flag. This covers
     protocol version 1 adapters, which cannot send the flag.
- An adapter sets `partial: true` whenever the run did not test everything it claims: failed files, a red
  baseline, retired shards, Pending mutants left at the end, a malformed ignore file (ADR 0001). It names the cause
  in `partialReason`. NoCoverage stays NoCoverage (with a reason such as "not covered by the selected tests"); it is
  never mapped to Ignored, because the score counts it.
- The controller turns a partial run into `RunOutcome.Partial`. A partial run is never stored as a full run: it is
  not `latest-full`, does not clear a stale badge, cannot be a baseline run, and is left out of scores and history.
- The CLI exits 4 for a partial run, and also for a finished run with a non-zero adapter exit, as a defensive rule.
  The exit-code precedence still applies: a partial run with no scored mutant exits 3.

### Comparable baseline (ratchet)

Terms as `CONTEXT.md` defines them:

- A **narrowed** run has tests the user narrowed (non-empty `tests`). An **audit** run has the `audit` flag. A
  **sampled** or **subset** run, including a `--since` diff run, is comparable over its overlap.
- **Overlap** is N / M:
  - M is the number of mutants in the current run whose status is not Ignored.
  - N is the number of those M whose position key is stable (not from an unreadable line, `v2:at:` or
    `stable=false`) and that also appear in the baseline with a status that is not Ignored.
  - The CLI prints "compared N of M mutants". `--min-overlap` is a fraction from 0 to 1, default 0.5.
  - Example: 10 non-Ignored current mutants, 3 with unstable keys, 4 stable keys found in the baseline and 3
    stable keys not in it. N = 4, M = 10, overlap 0.4, printed "compared 4 of 10 mutants": not comparable at the
    default 0.5.
- A baseline is **not comparable**, and the run exits 6, when any of these holds:
  1. no baseline is found;
  2. the overlap is 0, including M = 0;
  3. the overlap is below `--min-overlap`;
  4. the baseline or the current run is narrowed;
  5. the baseline's target differs from the current run's target;
  6. the baseline or the current run is an audit run.
- A fingerprint difference only warns.
- The comparability check runs before any regression check. When a baseline is not comparable, exit 6 is the only
  outcome.

### Regression (exit 5) on a comparable baseline

- **Newly survived** has the `CONTEXT.md` meaning: a mutant with the same key that was Killed or Timeout in the
  baseline and is Survived or NoCoverage in the current run.
- **Confirm re-run.** Before a newly survived mutant can fail the run, it is re-run once through the adapter's
  `mutantTarget`. Only a mutant that survives the re-run counts. The re-run decides the ratchet result only; the
  stored statuses do not change. A mutant whose re-run cannot be done (no `mutantTarget`, or the re-run fails)
  counts as a regression.
- **Whole-run score drop.** `--max-drop` compares the baseline's whole-run score with the current run's, not the
  shared keys. Exit 5 when the drop is greater than `--max-drop` points.
- **New survivors.** The CLI reports "N new mutants survived (not in baseline)": current Survived mutants whose key
  is not in the baseline. `--max-new-survivors N` fails the run with exit 5 when N is exceeded; without it the
  count is only reported.

### Exit codes

The table and precedence of ADR 0002 apply unchanged; this ADR defines the triggers of 4 (the partial-run rules),
5 (confirm re-run, new survivors, whole-run drop) and 6 (the comparability conditions).

## Consequences

- A protocol version 1 adapter keeps working, but its non-zero exit after `runFinished` counts as a partial run.
  This is intended.
- A ratchet against a baseline with no shared keys (for example `id:` keys against `v2:` keys) exits 6 instead of
  passing silently. The fix is to record a comparable baseline.
- A confirm re-run costs one extra mutant run per newly survived mutant, and only when a regression would
  otherwise fail the build.
