import { existsSync, readFileSync } from 'node:fs';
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
