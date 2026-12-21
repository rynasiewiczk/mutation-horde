import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { describe } from '../src/describe.mjs';

const cli = fileURLToPath(new URL('../src/cli.mjs', import.meta.url));

function project(coreVersion, files = ['package.json']) {
  const dir = mkdtempSync(join(tmpdir(), 'sjs-'));
  for (const f of files) writeFileSync(join(dir, f), '{}');
  if (coreVersion) {
    const pkg = join(dir, 'node_modules', '@stryker-mutator', 'core');
    mkdirSync(pkg, { recursive: true });
    writeFileSync(join(pkg, 'package.json'), JSON.stringify({ version: coreVersion }));
  }
  return dir;
}

const run = (...args) => spawnSync(process.execPath, [cli, ...args], { encoding: 'utf8' });

test('describe reports adapter, tool, sdk and mutators', () => {
  const d = describe(project('10.1.1'), '22.1.0');
  assert.deepEqual(d.adapter, { id: 'strykerjs', version: '1.0.0' });
  assert.equal(d.tool.version, '10.1.1');
  assert.deepEqual(d.sdk, { name: 'node', version: '22.1.0' });
  assert.ok(Array.isArray(d.mutators) && d.mutators.includes('ArithmeticOperator'));
  assert.deepEqual(d.warnings, []);
});

test('a core other than 10.1.1 adds a warning but still lists mutators', () => {
  const d = describe(project('10.2.0'));
  assert.equal(d.tool.version, '10.2.0');
  assert.equal(d.warnings.length, 1);
  assert.ok(d.mutators.length > 0);
});

test('inputs list the present files only', () => {
  const dir = project('10.1.1', ['package.json', 'pnpm-lock.yaml', 'stryker.config.mjs', 'tsconfig.json', 'mutation-ignore.json']);
  assert.deepEqual(describe(dir).inputs,
    ['package.json', 'pnpm-lock.yaml', 'stryker.config.mjs', 'tsconfig.json', 'mutation-ignore.json']);
  assert.deepEqual(describe(project('10.1.1')).inputs, ['package.json']);
});

test('cli describe prints JSON', () => {
  const r = run('describe', '--workspace', project('10.1.1'));
  assert.equal(r.status, 0);
  assert.equal(JSON.parse(r.stdout).adapter.id, 'strykerjs');
});

test('cli warns on stderr for a different core', () => {
  const r = run('describe', '--workspace', project('9.0.0'));
  assert.equal(r.status, 0);
  assert.match(r.stderr, /^warning: /);
});

test('missing Stryker gives one line naming the install command and non-zero exit', () => {
  const r = run('describe', '--workspace', project(null));
  assert.notEqual(r.status, 0);
  assert.equal(r.stderr.trim().split('\n').length, 1);
  assert.match(r.stderr, /npm install --save-dev @stryker-mutator\/core/);
});

test('unknown or missing command gives usage and 64', () => {
  for (const args of [['bogus'], []]) {
    const r = run(...args);
    assert.equal(r.status, 64);
    assert.match(r.stderr, /usage:/);
  }
});

test('package.json has no dependencies and a core peer dependency', () => {
  const pkg = JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8'));
  assert.equal(pkg.dependencies, undefined);
  assert.ok(pkg.peerDependencies['@stryker-mutator/core']);
});

import { checkResolvable, failureMessage, reinstallCommand } from '../src/describe.mjs';

/** A core whose package.json lists `semver` but whose own node_modules holds nothing: the hollow pnpm install. */
function hollow(lock) {
  const dir = project(null, ['package.json', ...(lock ? [lock] : [])]);
  const pkg = join(dir, 'node_modules', '@stryker-mutator', 'core');
  mkdirSync(join(pkg, 'node_modules', '.bin'), { recursive: true });
  writeFileSync(join(pkg, 'package.json'), JSON.stringify({ version: '10.1.1', dependencies: { semver: '^7.0.0' } }));
  return dir;
}

test('a hollow core is a BROKEN_INSTALL problem with the pnpm fix', () => {
  const p = checkResolvable(hollow('pnpm-lock.yaml'));
  assert.equal(p.code, 'BROKEN_INSTALL');
  assert.equal(p.severity, 'error');
  assert.match(p.detail, /Cannot resolve 'semver'/);
  assert.deepEqual(p.fix, [{ label: 'Reinstall dependencies', command: 'pnpm install' }]);
});

test('describe on a hollow core exits 1 with the BROKEN_INSTALL prefix', () => {
  const r = run('describe', '--workspace', hollow('yarn.lock'));
  assert.equal(r.status, 1);
  assert.match(r.stderr, /^BROKEN_INSTALL: StrykerJS is installed but incomplete \(missing semver\)/);
  assert.match(r.stderr, /Fix: yarn install/);
});

test('the fix command follows the lockfile', () => {
  assert.equal(reinstallCommand(project(null, ['package.json', 'yarn.lock'])), 'yarn install');
  assert.equal(reinstallCommand(project(null)), 'npm ci');
});

test('a missing configured runner is reported', () => {
  const dir = project('10.1.1');
  writeFileSync(join(dir, 'stryker.config.json'), JSON.stringify({ testRunner: 'vitest' }));
  assert.equal(checkResolvable(dir).missing, '@stryker-mutator/vitest-runner');
});

test('a healthy install and a missing core are not setup problems', () => {
  const dir = project('10.1.1');
  const pkg = join(dir, 'node_modules', '@stryker-mutator', 'core');
  writeFileSync(join(pkg, 'package.json'), JSON.stringify({ version: '10.1.1', dependencies: { semver: '^7' } }));
  mkdirSync(join(dir, 'node_modules', 'semver'), { recursive: true });
  writeFileSync(join(dir, 'node_modules', 'semver', 'package.json'), '{"version":"7.0.0"}');
  assert.equal(checkResolvable(dir), null);
  assert.equal(describe(dir).tool.version, '10.1.1');
  assert.equal(checkResolvable(project(null)), null);
});

test('a Cannot find package failure maps to BROKEN_INSTALL, keeping the raw text', () => {
  const dir = project(null, ['package.json', 'pnpm-lock.yaml']);
  const m = failureMessage(dir, new Error("Cannot find package 'semver' imported from /x/stryker-cli.js"));
  assert.match(m, /^BROKEN_INSTALL: .*\(missing semver\)/);
  assert.match(m, /Fix: pnpm install/);
  assert.match(m, /StrykerJS failed: Cannot find package 'semver' imported from/);
  assert.equal(failureMessage(dir, new Error('boom')), 'StrykerJS failed: boom');
});

test('the built-in command runner and a local plugin runner are not missing packages', () => {
  const dir = project('10.1.1');
  writeFileSync(join(dir, 'stryker.config.json'), JSON.stringify({ testRunner: 'command' }));
  assert.equal(checkResolvable(dir), null);
  writeFileSync(join(dir, 'stryker.config.json'), JSON.stringify({ testRunner: 'custom', plugins: ['./my-runner.mjs'] }));
  assert.equal(checkResolvable(dir), null);
});

test('a hoisted core above the workspace is checked too', () => {
  const outer = hollow('pnpm-lock.yaml');
  const inner = join(outer, 'packages', 'app');
  mkdirSync(inner, { recursive: true });
  writeFileSync(join(inner, 'package.json'), '{}');
  assert.equal(checkResolvable(inner).missing, 'semver');
});

test('only a bare package specifier is a broken install', () => {
  const dir = project(null);
  for (const s of ["./foo", "../x/y.js", "/abs/p.js", "C:\\p\\q.js"]) {
    assert.equal(failureMessage(dir, new Error(`Cannot find module '${s}'`)), `StrykerJS failed: Cannot find module '${s}'`);
  }
  assert.match(failureMessage(dir, new Error("Cannot find module '@scope/pkg/sub'")), /missing @scope\/pkg\)/);
});
