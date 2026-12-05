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
