import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

const CONFIG_FILES = ['stryker.config.json', 'stryker.config.mjs', 'stryker.config.js', 'stryker.config.cjs'];

const KEPT = new Set([
  'testRunner', 'checkers', 'checkerNodeArgs', 'typescriptChecker', 'tsconfigFile', 'vitest', 'jest', 'mochaOptions',
  'jasmineConfigFile', 'karma', 'tap', 'cucumber', 'commandRunner', 'buildCommand', 'testRunnerNodeArgs',
  'ignorePatterns', 'disableTypeChecks', 'symlinkNodeModules', 'packageManager', 'dryRunTimeoutMinutes',
  'maxTestRunnerReuse',
]);
/** Replaced by the adapter whatever the user wrote. */
const FORCED = new Set([
  'jsonReporter', 'eventReporter', 'incrementalFile', 'timeoutMS', 'concurrency', 'maxConcurrentTestRunners',
  'disableBail', 'testFiles', 'tempDirName', 'cleanTempDir', 'force', 'dryRunOnly',
]);
/** Dropped with one warning each, whenever present. */
const WARNED = new Set(['reporters', 'thresholds', 'dashboard', 'timeoutFactor', 'htmlReporter', 'clearTextReporter']);
/** Dropped with one warning when truthy: an off value is what the adapter forces anyway. */
const WARNED_WHEN_TRUTHY = new Set(['incremental', 'ignoreStatic', 'allowEmpty']);
const SILENT = new Set(['allowConsoleColors', 'fileLogLevel', 'logLevel', 'warnings', 'appendPlugins', '$schema']);

const STOCK_PLUGIN = /^@stryker-mutator\//;

const isEmpty = (v) => v === undefined || v === null || (Array.isArray(v) && v.length === 0);

/**
 * Filters a workspace Stryker config down to what the controller allows.
 * Returns the kept options, the warnings (one per dropped key) and whether the config asks for `inPlace`.
 */
export function filterUserConfig(config = {}) {
  const kept = {};
  const warnings = [];
  const drop = (key, why) => warnings.push(`Stryker config '${key}' dropped: ${why}`);

  for (const [key, value] of Object.entries(config)) {
    if (KEPT.has(key)) kept[key] = value;
    else if (FORCED.has(key) || SILENT.has(key) || key === 'inPlace' || key === 'coverageAnalysis') continue;
    else if (WARNED.has(key)) drop(key, key === 'timeoutFactor' ? 'the adapter owns timeoutFactor' : 'the controller owns it');
    else if (WARNED_WHEN_TRUTHY.has(key)) {
      if (value) drop(key, key === 'ignoreStatic' ? 'static mutants run against all tests' : 'the controller owns it');
    } else if (key === 'ignorers') {
      if (!isEmpty(value)) drop(key, 'an ignore plugin would hide untested code from the score');
    } else if (key === 'plugins') {
      const own = (Array.isArray(value) ? value : []).filter((p) => typeof p === 'string' && STOCK_PLUGIN.test(p));
      if (own.length) kept.plugins = own;
      if (!Array.isArray(value) || own.length !== value.length) drop(key, 'only @stryker-mutator plugins and the adapter\'s are loaded');
    } else if (key === 'mutate') {
      const negated = (Array.isArray(value) ? value : []).filter((p) => typeof p === 'string' && p.startsWith('!'));
      if (negated.length) kept.mutate = negated;
      if (!Array.isArray(value) || negated.length !== value.length) warnings.push("Stryker config 'mutate' positives dropped: the controller sets targets");
    } else if (key === 'mutator') {
      const { excludedMutations, plugins } = value ?? {};
      if (!isEmpty(excludedMutations)) kept.mutator = { excludedMutations: [...excludedMutations] };
      if (!isEmpty(plugins)) drop('mutator.plugins', 'a mutator plugin could bypass the controller');
    } else drop(key, 'not on the adapter\'s allowlist');
  }

  if (config.coverageAnalysis !== undefined) {
    if (config.coverageAnalysis === 'off') {
      kept.coverageAnalysis = 'perTest';
      warnings.push("Stryker config 'coverageAnalysis: off' forced to 'perTest': off empties coveredBy and breaks audit");
    } else kept.coverageAnalysis = config.coverageAnalysis;
  }
  return { config: kept, warnings, inPlace: config.inPlace === true };
}

/** The workspace's Stryker config (json, mjs, js or cjs), or an empty one when there is none. */
export async function loadUserConfig(workspace) {
  const name = CONFIG_FILES.find((n) => existsSync(join(workspace, n)));
  if (!name) return {};
  const file = join(workspace, name);
  if (name.endsWith('.json')) return JSON.parse(readFileSync(file, 'utf8'));
  const mod = await import(pathToFileURL(file).href);
  const value = mod.default ?? mod;
  return value && typeof value === 'object' ? { ...value } : {};
}
