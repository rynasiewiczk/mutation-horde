import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { run } from '../src/run.mjs';

const FIXTURE = fileURLToPath(new URL('./fixture', import.meta.url));
const installed = existsSync(join(FIXTURE, 'node_modules', '@stryker-mutator', 'core'));

/** The 8.3 short form of [dir], or the same path when the volume has no short names. */
function shortPath(dir) {
  return execFileSync('cmd.exe', ['/d', '/s', '/c', `"for %I in ("${dir}") do @echo %~sI"`], { encoding: 'utf8', windowsVerbatimArguments: true }).trim();
}

// A Windows workspace given in 8.3 form (C:\Users\RUNNER~1\..., as on CI runners): Vitest's related-files
// lookup compares long and short paths and finds no test, so the dry run fails unless the adapter runs
// StrykerJS from the long path.
test('a workspace given as an 8.3 short path still runs its tests', { skip: process.platform !== 'win32' || !installed, timeout: 240000 }, async (t) => {
  const parent = mkdtempSync(join(tmpdir(), 'strykerjs-'));
  const work = join(parent, 'long name with space');
  try {
    mkdirSync(work);
    const short = shortPath(work);
    if (short.toLowerCase() === work.toLowerCase()) {
      t.skip('no 8.3 short names on this volume');
      return;
    }
    cpSync(FIXTURE, work, { recursive: true, filter: (s) => !/node_modules|reports|\.stryker-tmp/.test(s) });
    symlinkSync(join(FIXTURE, 'node_modules'), join(work, 'node_modules'), 'junction');
    writeFileSync(join(work, 'mutation-ignore.json'), JSON.stringify({ rules: [] }));
    const reportPath = join(short, 'out', 'report.json');
    const eventsFile = join(short, 'events.ndjson');
    const exit = await run({ workspace: short, params: { reportPath, eventsFile, target: 'src/math.js' }, env: {} });
    const events = readFileSync(eventsFile, 'utf8').trim().split('\n').map((l) => JSON.parse(l));
    const finished = events.find((e) => e.type === 'runFinished');
    assert.equal(exit, 0, JSON.stringify(finished));
    const report = JSON.parse(readFileSync(reportPath, 'utf8'));
    assert.ok(report.files['src/math.js'].mutants.some((m) => m.status === 'Killed'));
    // Live events and the report path are workspace-relative too, not rebased from the long path onto the short one.
    assert.equal(finished.report, 'out/report.json');
    const planned = events.find((e) => e.type === 'planReady').mutants.map((m) => m.file);
    const tested = events.filter((e) => e.type === 'mutantTested').map((e) => e.file);
    assert.ok(tested.length > 0);
    assert.deepEqual([...new Set([...planned, ...tested])], ['src/math.js']);
  } finally {
    rmSync(parent, { recursive: true, force: true });
  }
});
