import { existsSync, readFileSync, realpathSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join } from 'node:path';

export const ADAPTER_ID = 'strykerjs';
export const ADAPTER_VERSION = '1.0.0';
export const PINNED_CORE = '10.1.1';
export const CORE_PACKAGE = '@stryker-mutator/core';
export const INSTALL_COMMAND = 'npm install --save-dev @stryker-mutator/core@10.1.1';
export const IGNORE_FILE = 'mutation-ignore.json';

const MUTATORS_BY_CORE = {
  '10.1.1': [
    'ArithmeticOperator', 'ArrayDeclaration', 'ArrowFunction', 'AssignmentOperator', 'BlockStatement',
    'BooleanLiteral', 'ConditionalExpression', 'CallExpression', 'EqualityOperator', 'LogicalOperator',
    'MethodExpression', 'ObjectLiteral', 'OptionalChaining', 'Regex', 'StringLiteral', 'UnaryOperator',
    'UpdateOperator',
  ],
};

const LOCKFILES = ['package-lock.json', 'npm-shrinkwrap.json', 'pnpm-lock.yaml', 'yarn.lock', 'bun.lock', 'bun.lockb'];
const STRYKER_CONFIGS = ['stryker.config.json', 'stryker.config.mjs', 'stryker.config.js', 'stryker.config.cjs'];
const TSCONFIGS = ['tsconfig.json'];

export const INPUT_GLOBS = [
  'package.json', '{package-lock.json,npm-shrinkwrap.json,pnpm-lock.yaml,yarn.lock,bun.lock,bun.lockb}',
  '{stryker.config.json,stryker.config.mjs,stryker.config.js,stryker.config.cjs}', 'tsconfig.json', IGNORE_FILE,
];

export class AdapterError extends Error {}

/** Stable prefix of an AdapterError message for a hollow install; the explorer maps it to a setup problem. */
export const BROKEN_INSTALL = 'BROKEN_INSTALL';

/** Install command for the package manager whose lockfile the workspace has: pnpm, yarn, else npm. */
export function reinstallCommand(workspace) {
  if (existsSync(join(workspace, 'pnpm-lock.yaml'))) return 'pnpm install';
  if (existsSync(join(workspace, 'yarn.lock'))) return 'yarn install';
  return 'npm ci';
}

/** The structured setup problem for a package Node cannot resolve (`from` is the requiring package, for the detail). */
export function brokenInstall(workspace, missing, from = CORE_PACKAGE) {
  return {
    code: BROKEN_INSTALL,
    severity: 'error',
    summary: 'StrykerJS is installed but incomplete',
    detail: `Cannot resolve '${missing}' from node_modules/${from}`,
    missing,
    fix: [{ label: 'Reinstall dependencies', command: reinstallCommand(workspace) }],
  };
}

/** The setup problem as an AdapterError message: `BROKEN_INSTALL: <summary> (missing X)` plus the fix command. */
export function brokenInstallMessage(problem) {
  return `${BROKEN_INSTALL}: ${problem.summary} (missing ${problem.missing}). ${problem.detail}. Fix: ${problem.fix[0].command}`;
}

/** Package names a stryker.config.json asks for: its test runner, checkers and plugins (JSON config only). */
function configuredPackages(workspace) {
  const file = join(workspace, 'stryker.config.json');
  if (!existsSync(file)) return [];
  let config;
  try { config = JSON.parse(readFileSync(file, 'utf8')); } catch { return []; }
  const names = [...(config.checkers ?? []).map((c) => `@stryker-mutator/${c}-checker`)];
  const plugins = (config.plugins ?? []).filter((p) => typeof p === 'string');
  // The `command` runner ships inside core, and a local plugin may provide the configured runner itself.
  if (typeof config.testRunner === 'string' && config.testRunner !== 'command' && !plugins.some((p) => p.startsWith('.'))) {
    names.push(`@stryker-mutator/${config.testRunner}-runner`);
  }
  for (const p of plugins) if (!p.startsWith('.') && !p.includes('*')) names.push(p);
  return names;
}

/**
 * Null when core, its dependencies and the configured runner/checkers all resolve; else the BROKEN_INSTALL problem.
 * Dependencies are resolved from core's real location, as Node does when core imports them.
 */
export function checkResolvable(workspace) {
  const fromWorkspace = createRequire(join(workspace, 'package.json'));
  let corePackageJson;
  for (let dir = workspace; ; dir = dirname(dir)) {
    const file = join(dir, 'node_modules', ...CORE_PACKAGE.split('/'), 'package.json');
    if (existsSync(file)) { corePackageJson = file; break; }
    if (dirname(dir) === dir) return null; // not installed at all: installedCoreVersion reports that
  }
  const coreDir = dirname(realpathSync(corePackageJson));
  const fromCore = createRequire(join(coreDir, 'package.json'));
  const core = JSON.parse(readFileSync(join(coreDir, 'package.json'), 'utf8'));
  for (const dep of Object.keys(core.dependencies ?? {})) {
    if (!resolves(fromCore, dep)) return brokenInstall(workspace, dep);
  }
  for (const name of configuredPackages(workspace)) {
    if (!resolves(fromWorkspace, name)) return brokenInstall(workspace, name, 'the workspace');
  }
  return null;
}

/** `StrykerJS failed: <raw>`; a missing-package failure becomes the BROKEN_INSTALL message, the raw text kept after it. */
export function failureMessage(workspace, failure) {
  const raw = String(failure?.message ?? failure);
  const m = /Cannot find (?:package|module) '([^']+)'/.exec(raw);
  if (!m || !isPackageName(m[1])) return `StrykerJS failed: ${raw}`;
  return `${brokenInstallMessage(brokenInstall(workspace, packageName(m[1])))}\nStrykerJS failed: ${raw}`;
}

/** A bare package specifier, not a relative or absolute path or a URL: those are not an incomplete install. */
function isPackageName(specifier) {
  return !/^([./\\]|[a-zA-Z]:|file:)/.test(specifier);
}

/** `semver/index.js` -> `semver`, `@a/b/x` -> `@a/b`. */
function packageName(specifier) {
  const parts = specifier.split('/');
  return specifier.startsWith('@') ? parts.slice(0, 2).join('/') : parts[0];
}

function resolves(req, name) {
  for (const target of [`${name}/package.json`, name]) {
    try { req.resolve(target); return true; } catch (e) {
      if (e?.code === 'ERR_PACKAGE_PATH_NOT_EXPORTED') return true; // present, just not exporting package.json
    }
  }
  return false;
}

/** Version of the core installed for the workspace, found like Node would (walking up node_modules). */
export function installedCoreVersion(workspace) {
  for (let dir = workspace; ; dir = dirname(dir)) {
    const file = join(dir, 'node_modules', ...CORE_PACKAGE.split('/'), 'package.json');
    if (existsSync(file)) return JSON.parse(readFileSync(file, 'utf8')).version;
    if (dirname(dir) === dir) break;
  }
  throw new AdapterError(`${CORE_PACKAGE} is not installed in ${workspace}: run \`${INSTALL_COMMAND}\``);
}

/** The mutator list of the nearest known version of the same major; the pinned list when the version is unknown. */
export function mutatorsFor(version) {
  return [...(MUTATORS_BY_CORE[version] ?? MUTATORS_BY_CORE[PINNED_CORE])];
}

export function inputsOf(workspace) {
  const present = (names) => names.filter((n) => existsSync(join(workspace, n)));
  return ['package.json', ...present(LOCKFILES), ...present(STRYKER_CONFIGS), ...present(TSCONFIGS), ...present([IGNORE_FILE])]
    .filter((n) => n !== 'package.json' || existsSync(join(workspace, n)));
}

export function describe(workspace, nodeVersion = process.versions.node) {
  const version = installedCoreVersion(workspace);
  const problem = checkResolvable(workspace);
  if (problem) throw new AdapterError(brokenInstallMessage(problem));
  const warnings = version === PINNED_CORE ? [] : [
    `installed ${CORE_PACKAGE} ${version} differs from the pinned ${PINNED_CORE}: the mutator list and reuse inputs may be wrong`,
  ];
  return {
    adapter: { id: ADAPTER_ID, version: ADAPTER_VERSION },
    tool: { name: CORE_PACKAGE, version },
    sdk: { name: 'node', version: nodeVersion },
    mutators: mutatorsFor(version),
    inputs: inputsOf(workspace),
    inputGlobs: INPUT_GLOBS,
    fingerprint: { coreVersion: version },
    warnings,
  };
}
