import { PINNED_CORE, CORE_PACKAGE, mutatorsFor } from './describe.mjs';
import { REPORTER_NAME } from './events-reporter.mjs';
import { filterUserConfig } from './user-config.mjs';

const REAL_RUNNERS = new Set(['vitest', 'jest', 'mocha']);
const SOURCE = /\.(?:[cm]?[jt]s|[jt]sx)$/;

/** The glob alone loads no runner under pnpm's strict layout, so a real runner is also named explicitly. */
const defaultPlugins = (testRunner) =>
  REAL_RUNNERS.has(testRunner) ? ['@stryker-mutator/*', `@stryker-mutator/${testRunner}-runner`] : ['@stryker-mutator/*'];

const major = (v) => String(v).split('.')[0];

/** A different major is refused; any other version than the pinned one only warns. */
export function checkCore(version) {
  if (version === PINNED_CORE) return { warnings: [] };
  const differs = `installed ${CORE_PACKAGE} ${version} differs from the pinned ${PINNED_CORE}: the mutator list and reuse inputs may be wrong`;
  if (major(version) !== major(PINNED_CORE)) {
    return {
      warnings: [differs],
      refusal: `${CORE_PACKAGE} ${version} is a different major than the pinned ${PINNED_CORE}: install ${PINNED_CORE}`,
    };
  }
  return { warnings: [differs] };
}

function globToRegExp(glob) {
  const escaped = glob.replace(/[.+^${}()|[\]\\]/g, '\\$&').replace(/\*/g, '.*').replace(/\?/g, '.');
  return new RegExp(`^${escaped}$`, 'i');
}

/** Mutators to exclude so only the include globs run, exclude winning; unmatched globs come back as warnings. */
export function excludedMutators(selection, mutators) {
  const include = selection?.include ?? [];
  const exclude = selection?.exclude ?? [];
  const warnings = [];
  const matcher = (globs) => globs.map((g) => ({ glob: g, re: globToRegExp(g) }));
  const inc = matcher(include);
  const exc = matcher(exclude);
  for (const { glob, re } of [...inc, ...exc]) {
    if (!mutators.some((m) => re.test(m))) warnings.push(`mutator glob '${glob}' matches no mutator`);
  }
  const excluded = mutators.filter(
    (m) => exc.some(({ re }) => re.test(m)) || (inc.length > 0 && !inc.some(({ re }) => re.test(m))),
  );
  return { excluded, warnings };
}

const EXTENSIONS = 'cjs|mjs|js|ts|mts|cts|jsx|tsx';
/** Stryker's own `mutate.default` for core 10.1.1, used only when the installed core's schema cannot be read. */
export const FALLBACK_MUTATE = [
  `{src,lib}/**/!(*.+(s|S)pec|*.+(t|T)est).+(${EXTENSIONS}|html|vue|svelte)`,
  `!{src,lib}/**/__tests__/**/*.+(${EXTENSIONS}|html|vue|svelte)`,
];

/** A directory target mutates its source files except tests, as Stryker's default does. */
function directoryPatterns(dir) {
  const base = dir.replace(/\/+$/, '');
  return {
    positive: `${base}/**/!(*.+(s|S)pec|*.+(t|T)est).+(${EXTENSIONS})`,
    negative: `!${base}/**/__tests__/**`,
  };
}

function mutateFor(targets, negated, defaultMutate) {
  if (targets.length === 0) return [...defaultMutate, ...negated];
  const positives = [];
  const negatives = [];
  for (const t of targets) {
    if (SOURCE.test(t)) positives.push(t);
    else {
      const d = directoryPatterns(t);
      positives.push(d.positive);
      negatives.push(d.negative);
    }
  }
  return [...positives, ...negatives, ...negated];
}

/**
 * Everything `run` hands to Stryker. `params`: reportPath, pluginPath, and optional timeout (seconds), jobs, target
 * (comma-separated files), tests (`;`-separated files), and ruleNegations (`!` patterns of path ignore rules). `selection` is the parsed MUTATION_MUTATORS.
 * Returns `{options, warnings}` or `{refusal, warnings}` when the run must not start.
 */
export function buildRun({ userConfig = {}, coreVersion, params, selection, defaultMutate = FALLBACK_MUTATE }) {
  const core = checkCore(coreVersion);
  const warnings = [...core.warnings];
  if (core.refusal) return { refusal: core.refusal, warnings };

  const filtered = filterUserConfig(userConfig);
  warnings.push(...filtered.warnings);
  if (filtered.inPlace) {
    return { refusal: "Stryker config sets 'inPlace: true': the controller runs StrykerJS in its sandbox only", warnings };
  }

  const user = filtered.config;
  const testRunner = user.testRunner ?? 'command';
  if (user.testRunner === undefined) {
    warnings.push(
      "no 'testRunner' in the Stryker config: the 'command' runner runs 'npm test' (lint and type checks too); set e.g. \"testRunner\": \"vitest\" in stryker.config.json",
    );
  }
  const mutators = mutatorsFor(coreVersion);
  const selected = excludedMutators(selection, mutators);
  warnings.push(...selected.warnings);
  const userExcluded = user.mutator?.excludedMutations ?? [];
  for (const name of userExcluded) warnings.push(`mutator '${name}' excluded by the Stryker config`);

  const targets = (params.target ?? '').split(',').map((t) => t.trim()).filter(Boolean);
  const tests = (params.tests ?? '').split(';').map((t) => t.trim()).filter(Boolean);

  const options = {
    ...user,
    testRunner,
    reporters: ['json', REPORTER_NAME],
    jsonReporter: { fileName: params.reportPath },
    plugins: [...new Set([...(user.plugins ?? defaultPlugins(testRunner)), params.pluginPath])],
    mutator: { excludedMutations: [...new Set([...userExcluded, ...selected.excluded])] },
    // `${timeout}` is added to the dry-run time (factor 1): a minimum, not a ceiling. Without it Stryker's own 1.5 factor applies.
    timeoutFactor: params.timeout === undefined ? 1.5 : 1,
    incremental: false,
    inPlace: false,
    allowEmpty: false,
    dryRunOnly: false,
    force: false,
    thresholds: { high: 80, low: 60, break: null },
  };
  if (params.timeout !== undefined) {
    const seconds = Number(params.timeout);
    if (Number.isFinite(seconds) && seconds > 0) options.timeoutMS = Math.round(seconds * 1000);
    else {
      warnings.push(`timeout '${params.timeout}' is not a positive number of seconds; Stryker's own timeout applies`);
      options.timeoutFactor = 1.5;
    }
  }
  if (params.jobs !== undefined) {
    const jobs = Number(params.jobs);
    if (Number.isInteger(jobs) && jobs > 0) options.concurrency = jobs;
    else warnings.push(`jobs '${params.jobs}' is not a positive integer; Stryker's own concurrency applies`);
  }
  const negated = [...new Set([...(user.mutate ?? []), ...(params.ruleNegations ?? [])])];
  if (targets.length > 0 || negated.length > 0) options.mutate = mutateFor(targets, negated, defaultMutate);
  if (REAL_RUNNERS.has(testRunner)) options.disableBail = true;
  if (testRunner === 'vitest' && tests.length > 0) options.testFiles = tests;
  return { options, warnings, excluded: selected.excluded };
}
