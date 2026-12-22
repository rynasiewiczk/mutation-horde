import { existsSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { basename, dirname, isAbsolute, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { FALLBACK_MUTATE, buildRun } from './config.mjs';
import { CORE_PACKAGE, failureMessage, installedCoreVersion } from './describe.mjs';
import { AUDIT_ENV, EVENTS_ENV, EXCLUDED_ENV, NARROWED_ENV, WORKSPACE_ENV, appendEvent } from './events-reporter.mjs';
import { IGNORE_FILE, applyIgnores, negatedPatterns, readIgnoreRules } from './ignores.mjs';
import { toWorkspacePath } from './paths.mjs';
import { listTargets } from './targets.mjs';
import { mapStatus } from './statuses.mjs';
import { loadUserConfig } from './user-config.mjs';

const PLUGIN_PATH = fileURLToPath(new URL('./events-reporter.mjs', import.meta.url)).replace(/\\/g, '/');

/** The report with workspace-relative `/` keys, final statuses only and no per-test data when nothing reports it. */
export function normalizeReport(report, { workspace, testRunner, excluded = [] }) {
  const files = {};
  let pending = 0;
  const dropped = new Set(excluded);
  for (const [name, file] of Object.entries(report.files ?? {})) {
    files[toWorkspacePath(workspace, name)] = {
      ...file,
      mutants: file.mutants.filter((m) => !dropped.has(m.mutatorName)).map((m) => {
        if (m.status === 'Pending') pending += 1;
        return { ...m, id: String(m.id), status: mapStatus(m.status) };
      }),
    };
  }
  const out = { ...report, files };
  if (report.testFiles && testRunner !== 'command') {
    out.testFiles = Object.fromEntries(Object.entries(report.testFiles).map(([n, t]) => [toWorkspacePath(workspace, n), t]));
  } else delete out.testFiles;
  return { report: out, pending };
}

/** The two failures core throws when the initial (dry) test run fails: `3-dry-run-executor.js`. */
const DRY_RUN_FAILURES = new Set([
  'There were failed tests in the initial test run.',
  'Something went wrong in the initial test run',
]);

/** The installed core's package directory and parsed package.json, found like Node would. */
function corePackage(workspace) {
  installedCoreVersion(workspace);
  for (let dir = workspace; ; dir = dirname(dir)) {
    const pkgDir = join(dir, 'node_modules', ...CORE_PACKAGE.split('/'));
    try {
      return { pkgDir, pkg: JSON.parse(readFileSync(join(pkgDir, 'package.json'), 'utf8')) };
    } catch (e) {
      if (e.code !== 'ENOENT') throw e;
    }
    if (dirname(dir) === dir) throw new Error(`${CORE_PACKAGE} is not installed in ${workspace}`);
  }
}

function coreEntry(workspace) {
  const { pkgDir, pkg } = corePackage(workspace);
  const root = pkg.exports?.['.'] ?? pkg.main;
  const rel = typeof root === 'string' ? root : (root?.import ?? root?.default);
  return pathToFileURL(join(pkgDir, typeof rel === 'string' ? rel : rel?.default)).href;
}

/** `mutate.default` from the installed core's schema; the 10.1.1 copy when it cannot be read. */
export function coreDefaultMutate(workspace) {
  try {
    const { pkgDir } = corePackage(workspace);
    const schema = JSON.parse(readFileSync(join(pkgDir, 'schema', 'stryker-schema.json'), 'utf8'));
    const value = schema.properties?.mutate?.default;
    if (Array.isArray(value) && value.length > 0 && value.every((v) => typeof v === 'string')) return value;
  } catch { /* fall back */ }
  return FALLBACK_MUTATE;
}

function parseJson(text, name) {
  if (!text) return undefined;
  try {
    return JSON.parse(text);
  } catch {
    throw new Error(`${name} is not valid JSON`);
  }
}

/**
 * The long form of [path] (no 8.3 short names), for a path that may not exist yet: its deepest existing ancestor
 * is resolved and the rest appended.
 */
function longPath(path) {
  const abs = resolve(path);
  if (existsSync(abs)) return realpathSync.native(abs);
  const parent = dirname(abs);
  return parent === abs ? abs : join(longPath(parent), basename(abs));
}

/** Runs StrykerJS for the controller. Resolves to the number of warnings emitted. */
export async function run({ workspace: given, params, env = process.env, importCore = (url) => import(url) }) {
  // One long form for every path: Stryker builds file names from the cwd, which must be the long path (from an
  // 8.3 short one, C:\\Users\\RUNNER~1\\..., Vitest's related-files lookup finds no test), and a short root
  // would not prefix them.
  const workspace = longPath(given);
  const eventsFile = longPath(resolve(workspace, params.eventsFile));
  const reportPath = isAbsolute(params.reportPath) ? longPath(params.reportPath) : resolve(workspace, params.reportPath);
  const emit = (event) => appendEvent(eventsFile, event);
  const warn = (message) => emit({ type: 'warning', message });

  const coreVersion = installedCoreVersion(workspace);
  const userConfig = await loadUserConfig(workspace);
  const selection = parseJson(env.MUTATION_MUTATORS, 'MUTATION_MUTATORS');
  const audit = env.MUTATION_AUDIT === '1';
  const ignores = readIgnoreRules(workspace);
  ignores.warnings.forEach(warn);
  const built = buildRun({
    userConfig,
    coreVersion,
    params: { ...params, reportPath, pluginPath: PLUGIN_PATH, ruleNegations: audit ? [] : negatedPatterns(ignores.rules) },
    selection,
    defaultMutate: coreDefaultMutate(workspace),
  });
  built.warnings.forEach(warn);
  if (!built.refusal && !audit) {
    const withoutMutants = ignores.rules.filter((r) => r.path !== undefined && !r.hasMutatorFilter);
    const files = listTargets(workspace, env).filter((t) => withoutMutants.some((r) => r.pathRe.test(t.target)));
    if (files.length > 0) {
      warn(`strykerjs: ${files.length} file(s) are excluded by path rules without mutators in ${IGNORE_FILE}: they have no mutants and are not reported as Ignored: ${files.map((t) => t.target).join(', ')}`);
    }
  }
  if (built.refusal) {
    warn(built.refusal);
    emit({ type: 'runFinished', partial: true, partialReason: built.refusal, error: built.refusal });
    return 1;
  }

  const configDir = mkdtempSync(join(tmpdir(), 'strykerjs-adapter-'));
  const configFile = join(configDir, 'stryker.config.json');
  writeFileSync(configFile, JSON.stringify(built.options));
  const adapterEnv = {
    [EVENTS_ENV]: eventsFile,
    [WORKSPACE_ENV]: workspace,
    [AUDIT_ENV]: audit ? '1' : '0',
    [NARROWED_ENV]: env.MUTATION_TESTS_NARROWED === '1' ? '1' : '0',
    [EXCLUDED_ENV]: JSON.stringify(built.excluded ?? []),
  };
  const previous = { env: Object.fromEntries(Object.keys(adapterEnv).map((k) => [k, process.env[k]])), cwd: process.cwd() };
  Object.assign(process.env, adapterEnv);
  rmSync(reportPath, { force: true });
  let failure;
  try {
    process.chdir(workspace);
    const { Stryker } = await importCore(coreEntry(workspace));
    await new Stryker({ configFile }).runMutationTest();
  } catch (e) {
    failure = e;
  }
  try {
    let raw;
    try {
      raw = JSON.parse(readFileSync(reportPath, 'utf8'));
    } catch (e) {
      if (!failure) {
        const message = `StrykerJS wrote no usable report at ${params.reportPath}: ${e.message}`;
        warn(message);
        emit({ type: 'runFinished', partial: true, partialReason: message, error: message });
        return 1;
      }
    }
    if (failure && raw === undefined) {
      const message = failureMessage(workspace, failure);
      if (DRY_RUN_FAILURES.has(String(failure.message))) {
        emit({ type: 'runFinished', partial: true, partialReason: message, error: message });
      } else warn(message);
      return 1;
    }
    const { report, pending } = normalizeReport(raw, {
      workspace,
      testRunner: built.options.testRunner,
      excluded: built.excluded,
    });
    const applied = applyIgnores({
      report,
      rules: ignores.rules,
      audit,
      narrowed: env.MUTATION_TESTS_NARROWED === '1',
      targets: listTargets(workspace, env).map((t) => t.target),
    });
    applied.warnings.forEach(warn);
    writeFileSync(reportPath, JSON.stringify(report));
    const finished = { type: 'runFinished', report: toWorkspacePath(workspace, reportPath) };
    if (audit && applied.unaudited > 0) finished.unaudited = applied.unaudited;
    const reasons = [];
    if (ignores.malformed) reasons.push(`${IGNORE_FILE} is not usable: no ignore rule was applied`);
    if (pending > 0) reasons.push(`${pending} mutant(s) never finished and became RuntimeError`);
    if (failure) {
      const message = failureMessage(workspace, failure);
      warn(message);
      reasons.push(message);
    }
    if (reasons.length > 0) Object.assign(finished, { partial: true, partialReason: reasons.join('; ') });
    emit(finished);
    return failure ? 1 : 0;
  } finally {
    process.chdir(previous.cwd);
    for (const [k, v] of Object.entries(previous.env)) {
      if (v === undefined) delete process.env[k]; else process.env[k] = v;
    }
    rmSync(configDir, { recursive: true, force: true });
  }
}
