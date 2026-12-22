---
status: accepted
---

# Mutation runs: file-level result reuse

## Context

A full mutation run re-tests every mutant, about 18 s each for Dart. Stryker (`--incremental`), PIT (history) and
cargo-mutants (`--in-diff`) all avoid re-testing what has not changed. The controller (ADR 0001) needs the same,
without carrying a stale status forward silently.

## Decision

**The unit is a whole file.** A file's stored mutant results are reused together or not at all. No mutant is
carried over individually while its file is re-tested.

**A file's results are reusable only when every input below matches the stored run.** Otherwise the file is
re-tested in full.

1. The file's own content hash.
2. Its closure: the content hashes of the transitive import closure (from the adapter's `listImports`) seeded with
   the file **and every test the run uses**. The tests the run uses are the selection on a restricted run of an
   adapter that declares `testSelection`, otherwise every discovered test (`tests.include` minus excludes). A test
   joining or leaving the run, or an edit to one of them or to anything it imports, is a mismatch. Every killer is
   a test the run used, so it and what it imports are members.
3. The manifests and the fingerprint (adapter tree hash and stamp, timeout, argv, excludes, protocol version, and
   the adapter's `describe` output: tool version, SDK, mutators, ignore-file hash).
4. A fresh `describe`. A key present in the stored fingerprint and absent now is a mismatch (reason "settings"),
   and every file is re-tested.

The mtime dependency check is not used: it compares mtimes, and a fresh CI clone gives every file a new mtime.

**Unknown input.** An unknown or empty test set, a seed missing from the import graph, or an unreadable file the
run's tests reach makes every closure unknown: every file is tested again, with a "Reuse is off" note. A target
file missing from the graph, or an unreadable file only it reaches, re-tests that file alone. An import graph that
names a path that is not workspace-relative with `/` separators (absolute, drive-lettered, backslashed) counts as
no graph.

**Status rules.** Killed, Survived, NoCoverage, CompileError and Ignored are reused when the closure is unchanged
(CompileError and Ignored are deterministic given the fingerprint; Ignored also needs the ignore file's hash, which
is in `describe`). Timeout, RuntimeError and Pending are never reused: they depend on the environment or are not
results.

**Reuse source.** The newest full run whose target is the same string as this run's target serves every file at
once. If it cannot serve (unreadable or pruned report, not `comparable`), nothing is reused; a `lib` run never
feeds a `lib/a.dart` run. A run is never a source if it is partial, a diff run, an Audit run (ADR 0001), not
`comparable` (key version), or if its stored report is unreadable or pruned. Reuse reads the full mutant records
from the report (location, replacement, `coveredBy`, `killedBy`), not only the statuses. Walking older runs per
file is a possible later step: it would only reuse more, never wrongly.

**Chains are bounded: 5 hops.** Each reused file records `reusedFrom` (the run id of its original verification)
and a hop count. A file whose count has reached 5 is re-tested, so one result cannot carry forward through changes
no hashed input sees. The bound is a constant, not user configuration, until evidence says otherwise.

**The stored run is honest about reuse.** It carries the current source, test and watched hashes for every file,
lists the reused files and keeps each reused file's original verification time, so a change made between the
original run and now is still seen as "modified after". When reports are merged, test and mutant ids are
remapped, since ids from two reports can collide.

**Defaults.** Reuse is on by default in the IDE and opt-in (`--reuse`) in the CLI. A CI gate should choose reuse
explicitly.

**Coarse edges are allowed.** An adapter whose language has no cheap file-level graph may emit edges at package
(PIT: Java and Kotlin) or project (Stryker.NET) level, as long as they over-approximate: an edge that is too wide
only makes the controller test more. A fallback ("edges to every file", for a source the adapter cannot parse or a
project it cannot load) points both ways, because closures follow edges forward only. PIT and Stryker.NET print each
package or project as a ring (one cycle through its files plus one edge per importing file to each imported ring),
so the output is linear in the file count and every closure equals the all-to-all closure.
`staleness.transitiveDepth` counts ring hops there, so a small depth can miss dependants in the same package or
project; reuse follows closures to the end and is not affected.

## What is hashed

- The closure above. Files of a `path:` dependency are hashed like any member once `listImports` reports an edge to
  them (a `..`-relative path when the package lies outside the workspace).
- Build and dependency files listed in `tests.manifests`. The PIT and Stryker.NET descriptors list theirs
  (`pom.xml`, `build.gradle[.kts]`, `*.csproj`, `Directory.Packages.props`, lock files), so editing one makes
  results Outdated. Hosted and git dependencies are covered only through a listed lock file. A tool config merged
  into `describe` (`stryker-config.json`) is covered by the fingerprint.
- Bytes, with one normalisation: CRLF is read as LF, so a checkout on another OS hashes the same. A comment-only
  change therefore re-tests the file.

## What is not hashed

- Assets and generated code, unless they appear in `tests.manifests` or the closure.
- Maven SNAPSHOT and version-range drift (Maven has no lock file).
- Environment: SDK or toolchain changes `describe` does not report, system time, network, test order and
  flakiness.
- Imports that are not statically visible (reflection, conditional or deferred loading, files read by path at run
  time).
- The tools' own incremental inputs. A result a tool reused is recorded as reused by the tool and is not counted as
  freshly verified.

## Why this is sound, and the limit of the claim

Reuse is sound **with respect to the hashed inputs**: if the file, the tests the run uses, their import closures,
the manifests and the fingerprint are byte-identical, the same mutants run against the same code with the same
tests and tool configuration, and a mutation result is deterministic apart from Timeout and RuntimeError, which are
not reused. The claim is no wider than that. `reusedFrom` and the hop bound exist because the hashed inputs
approximate everything that decides a status. PIT documents its own dependency assumption as "currently unproven",
and cargo-mutants warns that incremental runs do not replace a full test run. The same applies here: a periodic
full run remains the reference.

## Considered

- **Per-mutant reuse (Stryker-incremental style):** rejected. Whether a mutant is killed depends on the
  surrounding code and on which tests reach it, so a mutant unchanged at the text level can change status when its
  neighbours, callers or its tests' imports change. Deciding that safely needs per-mutant dependency tracking,
  which Stryker-JS documents as having blind spots, and its failure is silent: a stale status looks like a fresh
  one. Whole-file reuse needs no such reasoning. The cost, that a one-line edit re-tests the file's mutants, is
  accepted; diff mode covers that case without reusing anything.
- **Per-test closure digests** (seed each file only with the tests that reach it) would reuse more after a test
  edit. Not done yet; it is the next step if the measured gain after an edit matters.
- **Stryker.NET `--with-baseline`:** rejected. On `dotnet-stryker` 5.0.0 it reuses nothing against fresh full
  runs: the since filter it forces marks every mutant of an unchanged file `Ignored`
  ([stryker-net#1803](https://github.com/stryker-mutator/stryker-net/issues/1803)); a baseline Stryker wrote never
  matches because files are keyed by full path and looked up by relative path
  ([#3725](https://github.com/stryker-mutator/stryker-net/issues/3725),
  [#3892](https://github.com/stryker-mutator/stryker-net/issues/3892)); once keys match, a mutant selected for
  re-test gets its old status back; and in solution mode without `--test-project` edited files are not re-tested
  ([#4033](https://github.com/stryker-mutator/stryker-net/issues/4033)). The since filter also cannot see an edit
  to a dependency of an unchanged file, so even fixed it would need a way to force re-tests
  ([#4034](https://github.com/stryker-mutator/stryker-net/issues/4034)). The adapter keeps baseline mode off;
  each release is re-checked with the spike in `adapters/stryker_net/spike/`, and a `go` there reopens the question
  but enables nothing. Details: [the adapter README](../../adapters/stryker_net/README.md).

## Consequences

- A reuse decision is made by one pure function in `core` (`Reuse.kt`, inputs from `ReuseInputs.closure`, digest
  `Closures.digest`). It calls the staleness function for source, watched-path and config changes, so the two
  agree on those. Tests are judged by closure equality alone, while staleness keeps its own test rules, so a target
  can show a stale badge while its files are reused, and a fresh badge while they are not.
- On a run of several files, an edit to any test the run uses, or to anything such a test imports (including
  another target file), re-tests every file. On an unrestricted run, or any run of an adapter without
  `testSelection`, that is any test edit.
- Measured (`validation/measurement/RESULTS.md`, script `measure.py`, median of 3 runs, one synthetic workspace):
  an unchanged rerun reuses 51 of 51 files and saves 93% of the wall time on pit-maven (501 mutants), 50 of 51 and
  34% on stryker-net (650 mutants; the file without mutants forces an adapter start). A leaf, hub or test edit
  reuses 0 of 51 on both: the seeding rule on an unrestricted run, not an effect of package or project edges.
  `listImports` still ships for import-driven Outdated; the READMEs say reuse after an edit gives little on these
  adapters. A history entry after a full run is about 65-77 KB.
- A diff run applies no reuse inside changed files, and its results are never a reuse source. Diff mode mutates
  added and modified lines only, and an edit can weaken coverage of code the diff does not touch, so a diff run does
  not replace a full run. Pruning history keeps the newest full run of each target, so a burst of diff runs cannot
  remove the reuse source and the staleness baseline.
- PIT matches a mutant to changed lines by the line of the compiled bytecode, not through the SMAP, so code inlined
  from another file is matched against the wrong file's ranges. Documented, not fixed.
- The summary reports reuse by the controller and by a tool separately, and never counts them twice.
