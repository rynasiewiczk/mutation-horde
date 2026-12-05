import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { listImports } from '../src/imports.mjs';

function project(files) {
  const dir = mkdtempSync(join(tmpdir(), 'sjs i-'));
  for (const [f, body] of Object.entries(files)) {
    mkdirSync(dirname(join(dir, f)), { recursive: true });
    writeFileSync(join(dir, f), body);
  }
  return dir;
}

test('handles ESM, dynamic import, require, import type; test files are keys', () => {
  const dir = project({
    'src/a.js': "import { b } from './b.js';\nconst c = require('./c');\nimport('./d.mjs');\n",
    'src/b.js': '',
    'src/c.js': '',
    'src/d.mjs': '',
    'test/a.test.js': "import { a } from '../src/a.js';",
    'src/t.ts': "import type { X } from './types';\nexport * from './b';",
    'src/types.ts': '',
  });
  const r = listImports(dir, {});
  assert.deepEqual(r['src/a.js'], ['src/b.js', 'src/c.js', 'src/d.mjs']);
  assert.deepEqual(r['test/a.test.js'], ['src/a.js']);
  assert.deepEqual(r['src/t.ts'], ['src/b.js', 'src/types.ts']);
});

test('resolves extension-less, index and js-to-ts specifiers', () => {
  const dir = project({
    'src/a.ts': "import './lib';\nimport './b.js';",
    'src/lib/index.ts': '',
    'src/b.ts': '',
  });
  assert.deepEqual(listImports(dir, {})['src/a.ts'], ['src/b.ts', 'src/lib/index.ts']);
});

test('resolves tsconfig paths aliases', () => {
  const dir = project({
    'tsconfig.json': '{ // c\n "compilerOptions": { "baseUrl": ".", "paths": { "@app/*": ["src/*"], } } }',
    'src/a.ts': "import { x } from '@app/util';",
    'src/util.ts': '',
  });
  assert.deepEqual(listImports(dir, {})['src/a.ts'], ['src/util.ts']);
});

test('circular imports are listed both ways', () => {
  const dir = project({ 'a.js': "import './b.js'", 'b.js': "import './a.js'" });
  const r = listImports(dir, {});
  assert.deepEqual(r['a.js'], ['b.js']);
  assert.deepEqual(r['b.js'], ['a.js']);
});

test('bare package import is not an edge; unresolved relative is flagged', () => {
  const dir = project({ 'a.js': "import fs from 'node:fs';\nimport x from 'lodash';\nimport './gone';" });
  assert.deepEqual(listImports(dir, {})['a.js'], ['.mutation/unresolved/./gone']);
});

test('empty file has no imports', () => {
  assert.deepEqual(listImports(project({ 'a.js': '' }), {}), { 'a.js': [] });
});
