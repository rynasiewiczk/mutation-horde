import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, isAbsolute, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { buildRun } from './config.mjs';
import { CORE_PACKAGE, installedCoreVersion } from './describe.mjs';
import { EVENTS_ENV, WORKSPACE_ENV, appendEvent } from './events-reporter.mjs';
import { IGNORE_FILE, applyIgnores, negatedPatterns, readIgnoreRules } from './ignores.mjs';
import { toWorkspacePath } from './paths.mjs';
import { listTargets } from './targets.mjs';
import { mapStatus } from './statuses.mjs';
import { loadUserConfig } from './user-config.mjs';

const PLUGIN_PATH = fileURLToPath(new URL('./events-reporter.mjs', import.meta.url)).replace(/\\/g, '/');

/** The report with workspace-relative `/` keys, final statuses only and no per-test data when nothing reports it. */
export function normalizeReport(report, { workspace, testRunner }) {
  const files = {};
  let pending = 0;
  for (const [name, file] of Object.entries(report.files ?? {})) {
    files[toWorkspacePath(workspace, name)] = {
      ...file,
      mutants: file.mutants.map((m) => {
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

const DRY_RUN_FAILURE = /initial test run|dry.?run|failed tests/i;

function coreEntry(workspace) {
  installedCoreVersion(workspace);
  for (let dir = workspace; ; dir = dirname(dir)) {
    const pkgDir = join(dir, 'node_modules', ...CORE_PACKAGE.split('/'));
    try {
      const pkg = JSON.parse(readFileSync(join(pkgDir, 'package.json'), 'utf8'));
      const root = pkg.exports?.['.'] ?? pkg.main;
      const rel = typeof root === 'string' ? root : (root?.import ?? root?.default);
      return pathToFileURL(join(pkgDir, typeof rel === 'string' ? rel : rel?.default)).href;
    } catch (e) {
      if (e.code !== 'ENOENT') throw e;
    }
    if (dirname(dir) === dir) throw new Error(`${CORE_PACKAGE} is not installed in ${workspace}`);
  }
}

function parseJson(text, name) {
  if (!text) return undefined;
  try {
    return JSON.parse(text);
  } catch {
    throw new Error(`${name} is not valid JSON`);
  }
}

/** Runs StrykerJS for the controller. Resolves to the number of warnings emitted. */
export async function run({ workspace, params, env = process.env, importCore = (url) => import(url) }) {
  const eventsFile = resolve(workspace, params.eventsFile);
  const reportPath = isAbsolute(params.reportPath) ? params.reportPath : resolve(workspace, params.reportPath);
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
  });
  built.warnings.forEach(warn);
  if (built.refusal) {
    warn(built.refusal);
    emit({ type: 'runFinished', report: params.reportPath, partial: true, partialReason: built.refusal, error: built.refusal });
    return 1;
  }

  const configDir = mkdtempSync(join(tmpdir(), 'strykerjs-adapter-'));
  const configFile = join(configDir, 'stryker.config.json');
  writeFileSync(configFile, JSON.stringify(built.options));
  const previous = { events: process.env[EVENTS_ENV], workspace: process.env[WORKSPACE_ENV], cwd: process.cwd() };
  process.env[EVENTS_ENV] = eventsFile;
  process.env[WORKSPACE_ENV] = workspace;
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
        warn(`StrykerJS wrote no usable report at ${params.reportPath}: ${e.message}`);
        return 1;
      }
    }
    if (failure && raw === undefined) {
      const message = `StrykerJS failed: ${failure.message ?? failure}`;
      if (DRY_RUN_FAILURE.test(String(failure.message))) {
        emit({ type: 'runFinished', partial: true, partialReason: message, error: message });
      } else warn(message);
      return 1;
    }
    const { report, pending } = normalizeReport(raw, {
      workspace,
      testRunner: built.options.testRunner,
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
    if (ignores.malformed) Object.assign(finished, { partial: true, partialReason: `${IGNORE_FILE} is not usable: no ignore rule was applied` });
    if (pending > 0) Object.assign(finished, { partial: true, partialReason: `${pending} mutant(s) never finished and became RuntimeError` });
    if (failure) {
      const message = `StrykerJS failed: ${failure.message ?? failure}`;
      warn(message);
      Object.assign(finished, { partial: true, partialReason: message });
    }
    emit(finished);
    return failure ? 1 : 0;
  } finally {
    process.chdir(previous.cwd);
    if (previous.events === undefined) delete process.env[EVENTS_ENV]; else process.env[EVENTS_ENV] = previous.events;
    if (previous.workspace === undefined) delete process.env[WORKSPACE_ENV]; else process.env[WORKSPACE_ENV] = previous.workspace;
    rmSync(configDir, { recursive: true, force: true });
  }
}
