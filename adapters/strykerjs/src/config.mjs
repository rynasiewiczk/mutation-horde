import { PINNED_CORE, CORE_PACKAGE, mutatorsFor } from './describe.mjs';
import { REPORTER_NAME } from './events-reporter.mjs';
import { filterUserConfig } from './user-config.mjs';

const REAL_RUNNERS = new Set(['vitest', 'jest', 'mocha']);
const SOURCE = /\.(?:[cm]?[jt]s|[jt]sx)$/;
const SOURCE_GLOB = '**/*.{js,jsx,ts,tsx,mjs,cjs,mts,cts}';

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

const DEFAULT_MUTATE = '{src,lib}/**/!(*.+(s|S)pec|*.+(t|T)est).+(cjs|mjs|js|ts|mts|cts|jsx|tsx)';

function mutateFor(targets, negated) {
  if (targets.length === 0) return [DEFAULT_MUTATE, ...negated];
  const positives = targets.map((t) => (SOURCE.test(t) ? t : `${t.replace(/\/+$/, '')}/${SOURCE_GLOB}`));
  return [...positives, ...negated];
}

/**
 * Everything `run` hands to Stryker. `params`: reportPath, pluginPath, and optional timeout (seconds), jobs, target
 * (comma-separated files), tests (`;`-separated files), and ruleNegations (`!` patterns of path ignore rules). `selection` is the parsed MUTATION_MUTATORS.
 * Returns `{options, warnings}` or `{refusal, warnings}` when the run must not start.
 */
export function buildRun({ userConfig = {}, coreVersion, params, selection }) {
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
    plugins: [...new Set([...(user.plugins ?? ['@stryker-mutator/*']), params.pluginPath])],
    mutator: { excludedMutations: [...new Set([...userExcluded, ...selected.excluded])] },
    timeoutFactor: 1,
    incremental: false,
    inPlace: false,
    allowEmpty: false,
    dryRunOnly: false,
    force: false,
    thresholds: { high: 80, low: 60, break: null },
  };
  if (params.timeout !== undefined) options.timeoutMS = Math.round(Number(params.timeout) * 1000);
  if (params.jobs !== undefined) options.concurrency = Number(params.jobs);
  const negated = [...new Set([...(user.mutate ?? []), ...(params.ruleNegations ?? [])])];
  if (targets.length > 0 || negated.length > 0) options.mutate = mutateFor(targets, negated);
  if (REAL_RUNNERS.has(testRunner)) options.disableBail = true;
  if (testRunner === 'vitest' && tests.length > 0) options.testFiles = tests;
  return { options, warnings };
}
