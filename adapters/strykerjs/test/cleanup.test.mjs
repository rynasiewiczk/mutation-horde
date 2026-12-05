import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { cleanup } from '../src/cleanup.mjs';
import { main } from '../src/cli.mjs';

function workspaceWithSandbox() {
  const dir = mkdtempSync(join(tmpdir(), 'cleanup-'));
  mkdirSync(join(dir, '.stryker-tmp', 'sandbox-1', 'src'), { recursive: true });
  writeFileSync(join(dir, '.stryker-tmp', 'sandbox-1', 'src', 'a.js'), 'mutated');
  mkdirSync(join(dir, 'src'));
  writeFileSync(join(dir, 'src', 'a.js'), 'user');
  return dir;
}

test('cleanup removes .stryker-tmp and leaves user files', () => {
  const dir = workspaceWithSandbox();
  try {
    cleanup(dir);
    assert.ok(!existsSync(join(dir, '.stryker-tmp')));
    assert.equal(readFileSync(join(dir, 'src', 'a.js'), 'utf8'), 'user');
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('cleanup is harmless twice and with no sandbox, and works through the cli', async () => {
  const dir = workspaceWithSandbox();
  try {
    assert.equal(await main(['cleanup', '--workspace', dir]), 0);
    assert.equal(await main(['cleanup', '--workspace', dir]), 0);
    assert.ok(!existsSync(join(dir, '.stryker-tmp')));
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('cleanup after a crash removes a half-written sandbox', () => {
  const dir = workspaceWithSandbox();
  try {
    writeFileSync(join(dir, '.stryker-tmp', 'partial.lock'), '');
    cleanup(dir);
    assert.ok(!existsSync(join(dir, '.stryker-tmp')));
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
