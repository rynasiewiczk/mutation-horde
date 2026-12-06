# StrykerJS adapter

Runs [StrykerJS](https://stryker-mutator.io/docs/stryker-js/introduction/) 10.1.1 for the mutation controller, for
JavaScript (`strykerjs-js`) and TypeScript (`strykerjs-ts`) workspaces. Commands: `describe`, `listTargets`,
`listImports`, `run`, `cleanup` (see `src/cli.mjs`). The adapter is plain ES modules on Node 22 or newer with no
runtime dependencies.

## Version pin and the project's own tool

- **StrykerJS is pinned to 10.1.1.** The adapter imports `@stryker-mutator/core` from the **project's**
  `node_modules`, found by walking up from the workspace. It never bundles the tool, never runs `npx`, and never
  runs a project script (`npm test`): the Stryker test runner does that.
- Install it in the project: `npm install --save-dev @stryker-mutator/core@10.1.1`. The descriptor's prerequisite
  accepts any 10.x; a 10.x other than 10.1.1 is a warning, because the mutator list and the reuse inputs were
  checked against 10.1.1 only.
- **A different major is refused.** `run` emits a `runFinished` with `partial` and `error`, writes no report and
  exits 1 before Stryker starts. `describe` still answers, with the warning.
- `describe` finds the installed version in `node_modules` and reports it as the fingerprint's `coreVersion`, never
  `null`. If `@stryker-mutator/core` is not installed, `describe` and `run` fail with the install command.
- A TypeScript project needs TypeScript 6.x. StrykerJS 10.1.1 cannot read a TypeScript 7 config
  (`TSConfigPreprocessor` calls `ts.parseConfigFileTextToJson`, which TypeScript 7 removed); the spike's fixture pins
  6.0.3.

## Behaviour to know

- **Live events are on.** The adapter writes the run's events itself: a Reporter plugin (`src/events-reporter.mjs`)
  appends `planReady` and one `mutantTested` per mutant to the events file as StrykerJS reports them. There is no
  network endpoint and no proxy: the test suite may call any host. The adapter never sends `mutantStarted`, because
  StrykerJS has no per-mutant start hook.
- **The final report is authoritative.** After the run the adapter reads StrykerJS's JSON report, rewrites its keys
  as workspace-relative `/` paths, applies the ignore rules and writes the controller's report. The reporter applies
  the same ignore rules and mutator filter to each live mutant, so a live mutant reads the same as in the report.
- **Statuses.** The schema's seven statuses pass through (`Killed`, `Survived`, `NoCoverage`, `Timeout`,
  `CompileError`, `RuntimeError`, `Ignored`). Any other value becomes `RuntimeError`. A mutant still `Pending` when
  the run ends becomes `RuntimeError` and makes the run partial, with the count in `partialReason`.
- **Warnings** (user config filtering, version mismatch, ignore-rule problems, a refused `inPlace`) are `warning`
  events in the same events file, written by `run.mjs`. StrykerJS's own log lines are not shown.
- **Exit codes.** `0`: the run finished, a partial run included (the report's `partial` flag says so). `1`: the run
  was refused, no report was written, StrykerJS threw, or an adapter error (missing core, unreadable config). `64`:
  usage error. An unexpected exception outside those paths exits with Node's code `1`.
- **Cancelled and killed runs.** Each event is appended as it happens, so events already written stay in the
  events file. A process killed before `run.mjs` reaches its final write leaves no report and no `runFinished`
  event. `cleanup` removes only `.stryker-tmp/` in the workspace and runs after every end, including a cancel.
- **The sandbox.** `mutatesInPlace` is `false`: StrykerJS works on copies in `.stryker-tmp/`. A workspace config with
  `inPlace: true` is refused before Stryker starts. `incremental` is forced off; reuse is the controller's own
  file-level reuse (ADR 0030).

## Test runners and per-test data

- A run without a `testRunner` in the Stryker config uses `command`. The adapter then writes **no** `testFiles` and
  declares no per-test data, so the Per-test view stays empty and `killedBy` is absent.
- `vitest`, `jest` and `mocha` produce per-test data. `disableBail` is forced `true` for these, so `killedBy` lists
  every killing test, not only the first one. The spike verified vitest only; jest and mocha were not installed
  there, so their per-test output is unverified.
- The controller's test selection (`${tests}`) is passed to a `vitest` run as `testFiles`, applied to every mutant of
  the run. Other runners ignore it without a warning. The descriptor does not declare `testSelection`, so the
  controller does not offer the field for these workspaces.
- Install a runner plugin that matches the tests (`@stryker-mutator/vitest-runner`, `jest-runner` or
  `mocha-runner`). The descriptor's prerequisite checks for one, but the adapter runs under `command` without it.

## Timeouts and parallel jobs

- `${timeout}` sets `timeoutMS` and forces `timeoutFactor` to 1. StrykerJS adds `timeoutMS` to the dry run's time
  times the factor, so **`${timeout}` is a minimum per mutant, not a ceiling**. Without a timeout the factor is
  Stryker's own 1.5.
- A `timeoutFactor` in the Stryker config is dropped with a warning: the adapter owns it.
- `${jobs}` sets StrykerJS `concurrency`. Without it, Stryker picks its own. A value that is not a positive integer
  is a warning.

## Targets

- A file target becomes a `mutate` entry for that file. A folder target becomes `folder/**` source globs with test
  files and `__tests__/` excluded, the same as Stryker's own default.
- `listTargets` returns the workspace's source files (`.js`, `.jsx`, `.mjs`, `.cjs`, `.ts`, `.tsx`, `.mts`, `.cts`,
  not `.d.ts`), skipping `node_modules`, `dist`, `.git`, `.mutation` and `.stryker-tmp`. Test and spec files are
  paired with a source file by name, not mutated.
- `listImports` gives the import graph at file level (relative imports, `tsconfig` `paths` aliases, `require`
  and dynamic `import()`). Bare package specifiers are not edges. A relative or alias specifier that resolves to no
  file is recorded as the edge `.mutation/unresolved/<spec>`, a path that never exists on disk.

## User Stryker config

The adapter reads `stryker.config.{json,mjs,js,cjs}` from the workspace root and keeps only an allowlist.

- **Kept:** `testRunner`, `checkers`, `checkerNodeArgs`, `typescriptChecker`, `tsconfigFile`, `vitest`, `jest`,
  `mochaOptions`, `jasmineConfigFile`, `karma`, `tap`, `cucumber`, `commandRunner`, `buildCommand`,
  `testRunnerNodeArgs`, `ignorePatterns`, `disableTypeChecks`, `symlinkNodeModules`, `packageManager`,
  `dryRunTimeoutMinutes`, `maxTestRunnerReuse`. `coverageAnalysis` (except `off`, see below). `mutator.excludedMutations`
  (merged with the adapter's, one warning each). The `!` patterns of `mutate`. `plugins` that start with
  `@stryker-mutator/`.
- **Replaced by the adapter whatever the user wrote:** `jsonReporter`, `timeoutMS`, `concurrency`, `disableBail`,
  `testFiles`, `tempDirName`, `cleanTempDir`, `force`, `dryRunOnly`, `incrementalFile`, `eventReporter`. `reporters`
  is always JSON plus the events reporter.
- **Dropped with a warning each:** `reporters`, `thresholds` (`break` is forced off), `dashboard` (no upload),
  `timeoutFactor`, `htmlReporter`, `clearTextReporter`, `ignorers` (an ignore plugin would turn mutants into
  `Ignored` and hide untested code from the score), `mutator.plugins`, `plugins` other than `@stryker-mutator/*`, a
  `mutate` positive (the controller sets targets), and any key not on the list. `incremental`, `allowEmpty` and
  `ignoreStatic` are dropped with a warning only when truthy. `inPlace: true` refuses the run.
- **`coverageAnalysis: "off"` is forced to `perTest`**, with a warning: `off` empties `coveredBy` and breaks audit.

## Ignore rules (`mutation-ignore.json`)

The file is `{"rules": [...]}`. Each rule needs exactly one of `path` or `call`, a non-empty `reason`, and an optional
`mutators` list (case-insensitive globs over StrykerJS mutator names such as `ArithmeticOperator`). A malformed file
applies no rule, warns once and makes the run partial. A malformed rule is dropped with its own warning.

- **A `path` rule without `mutators`** is passed to StrykerJS as a `!` pattern in `mutate`. Those files are never
  mutated, so they have no mutants and leave the score's denominator. The adapter warns with the count of excluded
  files. They are not reported as `Ignored`.
- **Every other rule is applied after testing.** A mutant the rule covers is relabelled `Ignored`, with its tested
  status in the reason: `<reason> (ignored by mutation-ignore.json#<index>; tested: Survived)`. The mutants were
  still built and run, so they cost time. One warning per rule says so.
- **A `call` rule** names a method (`<method>` or `<receiver>.<method>`). It matches a mutant that starts inside a
  call's argument list in the file's source. This is a lexical match: the adapter cannot resolve types, so an
  instance variable matches by spelling and a qualified rule never matches `a?.M()` (no receiver).
  Strings, template text and comments are blanked before the scan.
- **Stale rules warn.** A `path` rule without `mutators` is stale when no workspace file matches it. Any other rule is
  stale when the files it applies to have no mutant it matches. Both get `stale ignore rule`.
- **Mutator filters** are globs matched against StrykerJS's own mutator names. A glob that matches none of them never
  matches a mutant.

## Comment ignores

- `// Stryker disable next-line <mutatorName>: <reason>` and `// Stryker disable` blocks are StrykerJS's own ignores,
  honoured as written. The mutator name is the StrykerJS name (case-insensitive) or `all`.
- The adapter names the comment on each ignored mutant: `ignored by <path>:<line>`, where `<line>` is the comment for a
  `next-line` or the opening line of a block.
- **`ignoreMarkerDialect` is `stryker-js`**: the Explorer's Ignore... action writes `// Stryker disable next-line
  <mutatorName>: <reason>`. The `stryker` dialect (`disable once`) is Stryker.NET's form and StrykerJS does not read it.
- The adapter does not read `// mutation-ignore` comments in JavaScript or TypeScript; only the rules file and
  StrykerJS's own comments count.

## Audit run (`MUTATION_AUDIT=1`)

- Rules are **not** handed to StrykerJS: their mutants are tested and keep their status. Each gets an `auditVerdict`
  and an `auditIgnore` (`mutation-ignore.json:path=...` or `call=...`).
- Verdicts: `Killed` is `noLongerNeeded`; `Survived` is `stillNeeded`, or `inconclusive` with `MUTATION_TESTS_NARROWED=1`;
  `NoCoverage` is `uncovered`; `Timeout`, `CompileError`, `RuntimeError` and `Ignored` are `inconclusive`.
- **What audit cannot test:** `// Stryker disable` comments. StrykerJS does not run them at all (they are removed at
  instrumentation, with no option to run them), so their verdict is unknown. The adapter counts them in
  `runFinished.unaudited` and names them in the reason.
- A rule-covered mutant that StrykerJS itself reports `Ignored` (for example by a comment) gets an `inconclusive`
  verdict. The run warns once with the count.
- Narrowed runs (a `vitest` run with `testFiles`) make `Survived` mean "not killed by the selected tests", so the
  verdict is `inconclusive` rather than `stillNeeded`.

## Static mutants

`ignoreStatic` stays off, the StrykerJS default: static mutants run against all tests. A user `ignoreStatic: true` is
dropped with a warning that says so. The README's claim and the adapter's behaviour match.

## Mutator selection

With `mutatorSelection` the controller sets `MUTATION_MUTATORS`. The adapter excludes the names the include/exclude
globs leave out via `mutator.excludedMutations`, so exclude wins and excluded mutants are never generated (the
descriptor declares `pre-test-filter`). The core's 10.1.1 list is `ArithmeticOperator`, `ArrayDeclaration`,
`ArrowFunction`, `AssignmentOperator`, `BlockStatement`, `BooleanLiteral`, `ConditionalExpression`, `CallExpression`,
`EqualityOperator`, `LogicalOperator`, `MethodExpression`, `ObjectLiteral`, `OptionalChaining`, `Regex`,
`StringLiteral`, `UnaryOperator`, `UpdateOperator`. A glob that matches none is a warning. An include that names no
mutator selects nothing: the run has zero mutants, with the warning.

## Capabilities

Claimed by the descriptor (`core/src/main/resources/adapters/strykerjs-*.json`):

| Capability | Promise |
|---|---|
| `liveEvents` | `mutantTested` events as StrykerJS finishes each mutant (Reporter plugin, no network). |
| `fileTarget` | `${target}` is a comma-separated list of file or folder paths under the workspace. |
| `mutantTimeout` | `${timeout}` seconds per mutant as a minimum (see above). |
| `parallelJobs` | `${jobs}` mutants at a time, as StrykerJS `concurrency`. |
| `mutatorSelection` | `pre-test-filter`: excluded mutators are never generated. |
| `ignores` | `path` and `call` rules from `mutation-ignore.json`, and `stryker-js` comment ignores. |
| `audit` | `MUTATION_AUDIT=1`, with the limits above. |

Not claimed, with the reason:

- `testSelection`: not in the shipped descriptor, which is static. The adapter honours `--tests` under `vitest` only;
  declaring it for `vitest` alone needs a per-run capability the controller does not have yet, so the field is
  hidden for every StrykerJS workspace.
- `changedLines`: a mutant that straddles a `mutate` range edge is dropped by StrykerJS, so the adapter cannot widen
  ranges to the changed lines yet.
- `sample`: StrykerJS has no per-target sampling option.
- `nested`: no variable reaches the adapter to choose subfolders.
- `mutantTarget` and `stableIds`: mutant ids are sequential and renumber on any edit, so a `MUTATION_RERUN` id cannot
  be found again reliably.
- `baselineRuns`: StrykerJS runs one dry run; the repeated Unmutated runs with per-test outcomes are not exposed.
  Revisit against `adapters/contract/unmutated-run-cases.json`.

## Reuse and the import graph

- `describe` reports `inputs` (`package.json`, the lockfile, the Stryker config, `tsconfig.json`, `mutation-ignore.json`
  when present), `inputGlobs`, the mutator list keyed by the installed core version, and `fingerprint.coreVersion`.
- `listImports` gives the file-level graph for the controller's reuse. A file's dependencies are its relative
  imports and its `tsconfig` aliases, resolved to real files.

## Tests

- `npm test` (from this directory): `node --test test/*.test.mjs`. The fixture under `test/fixture/` has its own
  `node_modules`, so the run-level tests use a real StrykerJS.

## Limits

- StrykerJS's `// Stryker disable` comments cannot be audited (see Audit run).
- `jest` and `mocha` per-test output is unverified (see Test runners).
- A TypeScript 7 project does not run until TypeScript 6.x is installed (see Version pin).
