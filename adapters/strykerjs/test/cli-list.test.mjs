import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { main } from '../src/cli.mjs';

function sink() {
  let text = '';
  return { write: (s) => { text += s; }, get text() { return text; } };
}

function workspace() {
  const dir = mkdtempSync(join(tmpdir(), 'sjs cli-'));
  mkdirSync(join(dir, 'src'));
  writeFileSync(join(dir, 'src', 'a.js'), "import { b } from './b.js';\n");
  writeFileSync(join(dir, 'src', 'b.js'), 'export const b = 1;\n');
  writeFileSync(join(dir, 'src', 'a.test.js'), "import './a.js';\n");
  return dir;
}

test('listTargets prints the targets as JSON', async () => {
  const out = sink();
  assert.equal(await main(['listTargets', '--workspace', workspace()], out, sink()), 0);
  assert.deepEqual(JSON.parse(out.text), [
    { target: 'src/a.js', tests: ['src/a.test.js'] },
    { target: 'src/b.js', tests: ['src/a.test.js'] },
  ]);
});

test('listImports prints the import graph as JSON', async () => {
  const out = sink();
  assert.equal(await main(['listImports', '--workspace', workspace()], out, sink()), 0);
  const graph = JSON.parse(out.text);
  assert.deepEqual(graph['src/a.js'], ['src/b.js']);
  assert.deepEqual(graph['src/a.test.js'], ['src/a.js']);
});
