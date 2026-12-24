# Stryker.NET adapter

Runs [Stryker.NET](https://stryker-mutator.io/docs/stryker-net/introduction/) (5.0.0 or newer) for
the mutation controller. Commands: `describe`, `listTargets`, `run`, `cleanup` (see `Program.cs`).

## Behaviour to know

- **Results arrive at the end of the run.** Stryker.NET has no usable live event source by default, so the
  adapter reads its JSON report after the run and only then emits `planReady` and each
  `mutantTested`. A cancelled run gives no partial results. Live events are opt-in; see
  [Live events](#live-events-run---live-on).
- **`StrykerOutput/` is gitignored.** The wizard adds it to the project's `.gitignore` for hand-run
  `dotnet stryker`.
- **Build output is restored after every run.** Stryker.NET puts the mutated assembly into each
  referencing test project's `bin/`. `cleanup` (and the end of every `run`) rebuilds the solution
  with node reuse off. A failed rebuild is a warning that does not replace the run's result.
- **Statuses.** CompileError is excluded from the score. In a run filtered to selected tests,
  NoCoverage stays NoCoverage with the reason "not covered by the selected tests". A leftover
  Pending stays in `planReady` only: it is left out of the written report (the schema allows none), sends no `mutantTested`, and makes the run partial (`partial: true`, counted in `partialReason`). Ignored keeps Stryker's reason.
- **The user's `stryker-config.json`** (read from the first test project's folder, JSON only) is merged into the generated
  `-f` file by an allowlist: `ignore-methods` and `ignore-mutations` are unioned with the adapter's, `test-case-filter` is
  combined as `(user)&(adapter)`, `additional-timeout`, `mutation-level`, `coverage-analysis`, `disable-bail` and
  `configuration` are kept, and the `!` patterns of `mutate` go on the command line. Every other key is dropped with one
  warning each, among them `solution` (runs use project mode), `thresholds` (`break` is forced to 0), `reporters`, `since`
  and the whole `baseline` section (Stryker.NET 5.0.0 switches baseline mode on for any section, and that mode hides
  unchanged files, stryker-net#1803). A `dashboard-url` or a non-disk `baseline.provider` is an error before Stryker.NET
  starts, and `STRYKER_DASHBOARD_API_KEY` is removed from its environment.
- **Ignore rules (`mutation-ignore.json`).** Support is partial.
  - A `path` rule without `mutators` becomes `-m "!<glob>"` (rebased to the source project); a `call` rule without
    `mutators` becomes an `ignore-methods` entry. Stryker.NET reports those mutants Ignored, and the adapter re-matches
    each one with its own matcher to name the rule: `<reason> (ignored by mutation-ignore.json#<index>)`.
    A mutant removed by the user's own `!` pattern or `ignore-methods` entry shows `stryker-config.json ...` as its source.
  - A rule with `mutators` is not given to Stryker.NET: its mutants are tested, then relabelled Ignored with the tested
    status in the reason, and one warning per rule says so. Mutants still cost build and test time.
  - The `call` match is a lexical heuristic over the file's source text (strings, chars and comments blanked): a
    mutant belongs to a call when it starts inside `receiver.Method(...)`. The name matching mirrors Stryker.NET 5.0.0's
    `ignore-methods`: case-insensitive, the pattern may match any dotted suffix of the receiver chain, `*` is a run of
    non-dot characters and `?` is a literal; `a?.M()` has no receiver, so a qualified rule never matches it. It cannot
    resolve types or overloads (a rule matches every overload, an instance variable matches by spelling), and Stryker.NET
    also ignores more than the call's arguments (stryker-net#4026, #3945, #3007). The gaps are reported in both directions:
    a rule that matches a mutant Stryker.NET still tested warns "did not ignore"; mutants Stryker.NET ignored that no rule
    explains are counted in one warning (or named as the user's own `ignore-methods`, when the adapter wrote none).
  - A `path` rule on a target, or a `call` rule whose method a target calls, to which no mutant is attributed gets a
    stale warning. A mutator display name the adapter does not know (`MutatorTypes`, tested against
    `mutator_type_cases.json`; the report carries the result as `ignoreMarkerFilter`) never matches a `mutators` filter.
- **`// Stryker disable` comments** are Stryker.NET's own ignores and are honoured as written. The adapter names the
  comment on each ignored mutant (`<path>:<line>`; a `disable` block by its opening line, found by a source scan) and
  warns about a comment that ignores nothing in the target. A `// mutation-ignore` comment in C# is not read: one warning.
  Comment ignores cannot be audited (see the Audit run).
- **Microsoft.Testing.Platform test projects** (xUnit v3, TUnit) are not run. A target that only
  MTP projects reach fails the run.

- **Baseline mode (`run --baseline-dir DIR`) stays off: spike verdict NO-GO (2026-11-20).** The adapter code and the
  `${historyDir}` placeholder stay, but `core/src/main/resources/adapters/stryker-net.json` does not pass
  `--baseline-dir`, and it must not.
  - **Evidence:** `spike/` holds the fixture, `run_spike.sh`, and per-case `spike/evidence/5.0.0/<case>/`. Each case
    dir has an `expect.txt` written before its runs, the reports, `*.tsv` and `*.diff-vs-fresh.txt`; the logs are
    gitignored.
  - **Method:** read against the `dotnet-stryker@5.0.0` tag (commit 6e77a34) and confirmed by running 5.0.0.
  - **Upstream:** tracked in `spike/upstream-issues.md`.

  No flag set gives the status of a fresh full run:
  - **Unchanged files are never reused.** `--with-baseline[:target]` switches on the since filter. The since filter
    drops every mutant of an unchanged file, and `BroadcastMutantFilter` marks each dropped mutant `Ignored`
    ("Removed by since filter"). This is
    [stryker-net#1803](https://github.com/stryker-mutator/stryker-net/issues/1803) (open), and it is the blocker for
    unchanged files. Two more things stand in the way:
    - A baseline Stryker wrote does not match anyway. The JSON report keys `files` by full path, and
      `BaselineMutantFilter` looks files up by relative path
      ([stryker-net#3725](https://github.com/stryker-mutator/stryker-net/issues/3725) /
      [#3892](https://github.com/stryker-mutator/stryker-net/issues/3892), open).
    - Upstream measurements show that fixing the keys alone still leaves unchanged files `Ignored`.

    In our runs, an unchanged file comes back all `Ignored`, never Killed or Survived:
    - This fails the no-change rerun (8 of 8 mutants differ from the fresh run). The dependency edit, the uncommitted
      edits and the committed edit fail the same way.
    - The reason text is not "Mutant not changed compared to target commit" (that is master's wording).
    - "Result based on previous run", the marker the verdict counts as carried, was never observed in our reports.
  - **Filter order.** Since runs before Baseline. Once the keys match, the baseline writes the old status back over
    mutants that since selected because a covering test changed: a stale carry. Upstream mentions it only as
    "possibly related" in #3892, with no issue of its own. The gate's `test-edit` and `test-weaken` cases catch it.
  - **The diff is unreliable for source edits.** In the solution-mode fixture without `--test-project`, the diff
    provider lists `src/Lib/*.cs` as "Changed test file"
    ([stryker-net#4033](https://github.com/stryker-mutator/stryker-net/issues/4033)), so an edited source file was
    not re-tested, committed or uncommitted; its mutants were `Ignored`.
    - A changed non-`.cs` file (csproj, sln) re-tests everything.
    - A test-file edit re-tested only the mutants its tests cover ("One or more covering tests changed"). That looked
      correct, but only because the baseline never matched; see "Filter order".
    - `--test-project tests/Lib.Tests/Lib.Tests.csproj` avoids the fallback: a committed `B.cs` edit is then
      re-tested (case `source-edit-with-test-project`). The unchanged `A.cs` still comes back `Ignored` (#1803), and
      nothing is carried.
  - **A first run is not a full run** (#1803). With no baseline, a clean tree and any resolvable target, every mutant is
    `Ignored`, and that is saved as the baseline; the next run carries the `Ignored`. A full first run needs a
    synthetic empty-tree commit as the target. It was the only way found; the log then says "Non-CSharp files in test
    project were changed".
  - **Target and key.**
    - `--version` must be non-empty (5.0.0: "Project version cannot be empty when baseline is enabled"); the master
      "branch name" fallback does not exist.
    - The target is matched as a branch name (substring), a tag, or a 40-char sha. `HEAD` fails ("No branch or tag or
      commit found with given target HEAD"). With no `master` branch, a run fails the same way unless a target is
      given.
    - A target equal to the branch being worked on diffs its own tip, so committed edits vanish.
  - **Baseline path.** `<output root>/baseline/<current branch>/stryker-report.json` (`-O` as given, not a
    `Baselines/` folder).
    - The key is the branch, not `--version`; `--version` is the key only on a detached HEAD.
    - Every run rewrites that one file from its own report, so a `-m` filtered run replaces it with that file only.
      In target A, B, A, the second A run found nothing.
    - On a detached HEAD with `--version keyA`/`keyB` the files stay separate, but the result is still `Ignored`.
  - **Carried statuses.** The source copies any status string (`Enum.Parse`), Timeout and RuntimeError included. It
    sets only status and reason, so `killedBy` is not carried; `coveredBy` is recomputed. A baseline written from a
    dirty tree is indistinguishable from a clean one. Neither is reachable in practice, since nothing is carried.

  The adapter's `FullRunReason` guards are therefore moot. Reuse for Stryker.NET stays the controller's file-level
  reuse (ADR 0003). To reproduce or re-check, see the next section.

## Reusing results (`listImports`)

`stryker-net-adapter.dll listImports --workspace DIR` prints the import graph for `--reuse` and import-driven Outdated, at
**project level** and without MSBuild evaluation: a `.cs` file depends on every file of its project (and of each project
whose folder contains it, or that links it with `Compile Include`) and of the projects in its `ProjectReference` closure.
An edit anywhere in a project re-tests the whole project, and an edit in a referenced project re-tests its dependants.

- Falls back to all-to-all (both directions, with a stderr note): a `.cs` file outside every project, a project that is not
  well-formed XML, a wildcard (`*`, `?`), `$(Var)`, `@(...)` or `%(...)` in a `Compile`/`ProjectReference` Include, any
  `<Import Project=...>` without `Sdk` (including `.projitems`), and a `Directory.Build.props`/`.targets` (also above the
  workspace) that adds items or imports another file. `;`-lists in an Include are split.
- A `ProjectReference` the graph cannot see (outside the workspace, a skipped folder, missing) ties the referencing project's
  files, and those of projects that reach it, to the never-existing `.mutation/unresolved/<project>`, so they are tested
  again every run. Files of such a project outside the workspace, and Directory.Build files above it, are not hashed.
- Only `.cs` files are keys: `.razor`, `.cshtml`, `.xaml`, `.resx`, embedded resources and F#/VB projects are not seen.
- The output is linear (a ring per project, one edge to the first file of each project in the closure), so
  `staleness.transitiveDepth` counts **ring hops**, not project steps: depth 1 does not mean "the whole project".
- `describe` reports `mutators` as the constant table of `MutatorTypes`; the real invalidation comes from the tool version,
  the merged `stryker-config.json` subset, `mutators` selection and the ignore file in the fingerprint.

## Re-checking on a new dotnet-stryker release

Baseline mode is re-decided per release by the spike, not by reading changelogs. From this adapter dir:

```bash
dotnet tool update -g dotnet-stryker --version X && PYTHON=python ./spike/run_spike.sh
```

- **Needs** git, the .NET SDK, Python and a global `dotnet-stryker`. A local tool manifest above the scratch dir is an
  error, since `dotnet stryker` could then run another version. Takes minutes; run it by hand, not in CI.
- **Writes** `spike/evidence/<version>/`, with the version from the `dotnet-stryker` row of `dotnet tool list -g`.
  - It writes to `<version>.partial/` and renames that only when the run completes. An existing dir is never
    overwritten; `EVIDENCE_DIR=dir` writes elsewhere.
  - Before the verdict, it greps the new evidence (logs excepted) for the scratch path and `Users/`. A hit is an
    error.
  - The last line printed is the verdict path, `spike/evidence/<version>/verdict.json`.
- **Exit code** 0 `go`, 1 `no-go`, 2 `error`. A setup failure or a crash is always 2, never 1. The rules are in
  `spike/summarize.py` (`verdict`):
  - `go` needs every required case to agree per mutant with a fresh full run, including `coveredBy`.
  - It also needs results actually carried from the baseline. In `rerun-no-change`, every mutant is carried.
  - In `test-edit` and `test-weaken`, the mutants covered by the edited tests are re-tested (carrying one is
    `stale-carry`) and every other mutant is carried.
  - The required cases are `rerun-no-change`, `dependency-edit`, `uncommitted-dependency-edit`,
    `uncommitted-source-edit`, `test-edit` and `test-weaken`.
  - Each edit case must flip a status against `seed-c0`, or it could not catch a stale carry.
  - `error` means the evidence cannot decide: a failed run, a missing or malformed report, an unreliable fresh run,
    a seed baseline that differs from its fresh run, or a non-discriminating case.
  - Informational cases are recorded and never decide.
- **Expected answer: `no-go`.** Two blockers stay even after the upstream bugs are fixed (#1803, #3725/#3892,
  #4033, and the filter order):
  - The since filter cannot see an edit to a dependency of an unchanged file, so `dependency-edit` and
    `uncommitted-dependency-edit` keep differing.
  - Expect `no-go` until Stryker can force a re-test of named files
    ([stryker-net#4034](https://github.com/stryker-mutator/stryker-net/issues/4034)).
- **A `go` switches nothing on.** It reopens Phase 1 of the closed track `mobile_strykerbaseline_20261119` as a new
  track. Whether per-mutant reuse is acceptable stays the user's decision (ADR 0003).
  - A carried result has no `killedBy` (Stryker does not carry it). A reopened track must take `killedBy` from the
    controller's own history, or show it as unknown, never empty.
- **Last checked:** 5.0.0, `no-go` (2026-11-20), frozen in `spike/evidence/5.0.0/`.
  - The dir predates the gate's `tool-version.txt`/`exit-codes.json`, so `verdict` on it directly says `error`.
  - Its `no-go` is reproduced by `test_verdict_on_the_frozen_5_0_0_evidence_is_no_go` in `tests/test_summarize.py`,
    which supplies those files.
  - Commit a new version's dir next to it, never over it.
## Stryker.NET 5.0.0 defaults the adapter keeps

Observed in the spike and not overridden:

| Option | Default |
|---|---|
| `TimeoutRatio` | 2 (a mutant times out after twice its baseline test time) |
| `AdditionalTimeout` | 10000 ms added on top |
| `Concurrency` | half the logical cores, unless the controller passes `${jobs}` |

## Tests

- `dotnet test tests/StrykerNetAdapter.Tests`: unit tests plus the `adapter`-category tests. Those run
  the real Stryker.NET on a copy of `tests/fixture` (Stryker.NET pinned by `tests/dotnet-tools.json`) and are
  skipped without `dotnet`.
- `./gradlew adapterContractTest` (from `../../ui`): the protocol contract suite over the same fixture.

## Unmutated test runs (flaky tests)

Comparing the runs is the pure step every adapter shares: it must pass all cases in `adapters/contract/unmutated-run-cases.json`.

With the `baselineRuns` capability the controller sets `MUTATION_BASELINE_RUNS=N`. Absent or 1 runs nothing extra: Stryker.NET's own initial run is the only baseline, so detection is opt-in. For N >= 2 the adapter runs `dotnet test` N times on each test project before Stryker.NET starts, with Stryker's `--framework`, its `--filter` (the run's `testSelection` ANDed with a user `test-case-filter`) and a TRX logger writing `unmutated/run<k>_<project>.trx` beside the report. **Cost: N extra builds and test runs on top of Stryker's own initial run.** A value below 1 or not a number is a warning and counts as 1; a single-mutant re-run (`MUTATION_RERUN`) runs none.

- A test is flaky when its outcome differs between runs or it ran in only one; the names (`Namespace.Class.Method`, the `testFiles` name form) go out in one `flakyTests` event before Stryker starts. Statuses never change because of flakiness.
- A test that fails in every run, or every run crashing (non-zero exit with no TRX, or a TRX that is `Aborted`), ends the run as a Partial run before any mutant is tested.
- The adapter passes `--break-on-initial-test-failure`, so a red suite at N = 1 is also a Partial run (it reads the "initial test run failed" log line; "no test has been detected" stays an adapter error) instead of mutating against a suite Stryker would otherwise partly ignore. When the Unmutated test runs found flaky tests the flag is left off (with a warning), so a flaky test that fails Stryker's own initial run does not make the run Partial (ADR 0001).
- Every Unmutated test run has `MUTATION_UNMUTATED_RUN=1` in its environment and Stryker's own runs do not, so a fixture test can flip only in the Unmutated runs. A test project whose filter matches no test writes an empty TRX and is skipped; a run in which no project ran a test is a setup error. A non-zero run whose TRX is missing or unreadable counts as crashed.

## Mutator selection

With the `mutatorSelection` capability the controller sets `MUTATION_MUTATORS` (`{"include":[...],"exclude":[...]}`, case-insensitive globs over Stryker.NET mutator types such as `String`, `Linq`). Stryker.NET has only an exclude option, so the adapter writes `ignore-mutations` into the generated `-f` config: include becomes every known type not matched, exclude is added on top (exclude wins). An unknown name is a run warning. An include that names no known type selects nothing: every type is ignored, so the run has zero mutants, with a warning. Mutants of an ignored type are dropped from the report (Stryker.NET creates them first and reports them as Ignored, "Removed by mutation type filter"), which is why the descriptor declares `mutatorSelection: "pre-test-filter"`. `ignore-mutations` accepts the type names in any letter case; the adapter writes them PascalCase.

## Live events spike (RealTimeDashboard, dotnet-stryker 5.0.0, 2026-11-29)

Verdict: **GO** for the loopback endpoint and the proxy guard. A Python recording server on `127.0.0.1` stood in for the
dashboard; nothing left the machine (the dashboard URL was always loopback, the API key a dummy).

- **Config:** `reporters: ["json","realtimedashboard"]` and `dashboard-url` are `-f` keys only (no CLI option for the
  URL); `--dashboard-api-key` is a CLI option. No `project-info` is needed: without it the paths end in `//`, with it
  they read `/api/real-time/<name>/<version>[?module=<module>]`. No browser opens (only a hint line).
- **Calls observed (fixture, 45 mutants):** `PUT /api/real-time/<name>/<version>` (chunked body, the full report
  schema: `files{path:{language,source,mutants[]}}`, `testFiles`, `thresholds`, `projectRoot`, `schemaVersion`), then
  `POST` batches (JSON array of mutants, 10, 10, 4: batches of up to 10; no `files` wrapper, so a mutant joins its
  file by id), `DELETE` at the end of testing, then `PUT /api/reports/<name>/<version>` (final report). Bodies use
  `Transfer-Encoding: chunked`: a listener must decode it (without it the reporter logged "Failed to upload").
- **Statuses:** the first PUT carries `Ignored` (12), `CompileError` (2), `NoCoverage` (7) and `Pending` (24); the
  batches carry only Killed, Survived and Timeout. So Ignored, CompileError and NoCoverage come from the first PUT.
- **Proxy:** `HTTP_PROXY`/`HTTPS_PROXY` at a closed port with `NO_PROXY=localhost,127.0.0.1,::1`: all calls reach the
  listener and the run is fine. The same proxy without `NO_PROXY`: no call reaches the listener, one `ERR Failed to
  upload` line, the run still exits 0 and scores the same. NuGet restore inside Stryker's build succeeded under the
  forced proxy (packages were already cached, so an uncached restore is not proven).
- **Results identical:** the fixture's per-mutant statuses are byte-identical plain, with the forced proxy and
  `NO_PROXY`, and with the proxy alone.
- **Not measured:** cancel mid-run, a Windows system proxy without loopback bypass, a PAC script, a test calling a
  local HTTP server under the forced proxy. The next tasks must cover them with tests; the environment proxy
  taking precedence over the system proxy is .NET's documented behaviour, not verified here.
- **Upstream tracker (stryker-net, searched 2026-11-29 for "real-time dashboard", "custom reporter", "realtime", "reporter"):** #2517 (closed, crash when a client disconnects), #2820 (closed, spaces removed in real-time items), #2691 (closed, queueing of state updates), #3933 (open, reports not written when a run is interrupted: bears on cancel, so the final PUT may be missing). None blocks the loopback design.

## Live events (`run --live on`)

Live events are opt-in: the descriptor's `liveEvents` question (default `off`) is passed as `--live` (`on` or `true` turns it on). With it on, the adapter hosts a loopback endpoint (a `TcpListener` on `127.0.0.1`, free port, no URL ACL) and runs
Stryker.NET with `-r json -r RealTimeDashboard`, a dummy `--dashboard-api-key` and `dashboard-url` / `project-info` in the
generated `-f` file. No other reporter that sends data over the network is enabled, and a `dashboard-url` in the user's
`stryker-config.json` is still an adapter error. The endpoint answers every call 2xx, malformed bodies included.

- **Events:** the first PUT is the plan (`planReady`, plus `mutantTested` for the Ignored, CompileError and NoCoverage mutants
  it already holds); each POST batch gives one `mutantTested` per mutant, joined to its file by id; a mutant repeated in a
  later batch gives nothing. Live state goes through the same translation as the final report (rule attribution, comment
  ignores, type filter), so relabelled and type-filtered mutants read the same live and at the end.
- **The final report stays authoritative:** its `planReady` is not repeated and no mutant is sent twice (the protocol rejects a
  repeated id). A mutant the reporter never sent is sent from the final report; one whose live form differs from the final
  report (location, mutator, status or reason) is not re-sent, and the run warns once with the count. A cancelled or failed run
  keeps the events it received and writes them as a Partial report. The log ends with `live events: N mutantTested sent live`.
- **Fail closed:** Stryker.NET's environment always gets `HTTP_PROXY`/`HTTPS_PROXY` (both cases) on the closed port
  `127.0.0.1:1` and `NO_PROXY=localhost,127.0.0.1,::1`, so .NET uses the environment proxy (not a Windows system or PAC proxy),
  the reporter reaches the endpoint, and any other outbound call fails. **Suites that call hosts other than `localhost` are not
  supported with Live events**; a red initial test run says so in one warning. A NuGet restore of uncached packages inside
  Stryker's build also fails under it (not proven either way, see the spike).
- **If the reporter sends nothing** (reporter absent or changed), the run still completes from the final report with one warning.

## Limits

- **Folder targets.** A target that is a folder becomes one `--mutate` glob equal to the folder, which matches no file: the run exits 0 and every mutant reads "Removed by mutate filter" (Ignored, so there is no score). A target equal to a project's own folder is refused ("is not in a C# source project"). Name the files instead. To be opened as a GitHub issue with the release track's backlog items.
