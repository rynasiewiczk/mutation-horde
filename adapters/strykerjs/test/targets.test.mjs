import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { listTargets } from '../src/targets.mjs';

function project(files) {
  const dir = mkdtempSync(join(tmpdir(), 'sjs t-'));
  for (const f of files) {
    mkdirSync(dirname(join(dir, f)), { recursive: true });
    writeFileSync(join(dir, f), '');
  }
  return dir;
}

test('lists sources with related tests as workspace-relative paths', () => {
  const dir = project(['src/a.js', 'test/a.test.js', 'src/b.ts', 'package.json']);
  assert.deepEqual(listTargets(dir, {}), [
    { target: 'src/a.js', tests: ['test/a.test.js'] },
    { target: 'src/b.ts', tests: [] },
  ]);
});

test('skips node_modules, .stryker-tmp, dist and nested roots', () => {
  const dir = project(['node_modules/x/i.js', '.stryker-tmp/s.js', 'dist/o.js', 'other/n.js', 'keep.js']);
  const out = listTargets(dir, { MUTATION_NESTED_ROOTS: 'other\n' });
  assert.deepEqual(out.map((t) => t.target), ['keep.js']);
});

test('empty project gives []', () => {
  assert.deepEqual(listTargets(project([]), {}), []);
});

test('a file reachable twice is listed once', () => {
  const dir = project(['a.js', 'a.test.js', 'a.spec.js']);
  const out = listTargets(dir, {});
  assert.equal(out.length, 1);
  assert.deepEqual(out[0].tests, ['a.spec.js', 'a.test.js']);
});

test('paths with spaces are kept', () => {
  const dir = project(['my dir/my file.js', 'my dir/my file.test.js']);
  assert.deepEqual(listTargets(dir, {}), [{ target: 'my dir/my file.js', tests: ['my dir/my file.test.js'] }]);
});

test('skips the extracted adapter under .mutation', () => {
  const dir = project(['.mutation/adapters/strykerjs/src/cli.mjs', 'keep.js']);
  assert.deepEqual(listTargets(dir, {}).map((t) => t.target), ['keep.js']);
});
