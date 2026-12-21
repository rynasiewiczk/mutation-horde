import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { run } from '../src/run.mjs';

const loc = { start: { line: 1, column: 1 }, end: { line: 1, column: 2 } };
const goodReport = { schemaVersion: '2', files: { 'src/a.js': { language: 'javascript', source: 'x', mutants: [{ id: '1', mutatorName: 'X', replacement: 'y', location: loc, status: 'Killed' }] } } };

function setup() {
  const dir = mkdtempSync(join(tmpdir(), 'fail-'));
  mkdirSync(join(dir, 'node_modules', '@stryker-mutator', 'core'), { recursive: true });
  writeFileSync(join(dir, 'node_modules', '@stryker-mutator', 'core', 'package.json'), JSON.stringify({ name: '@stryker-mutator/core', version: '10.1.1', main: 'index.js' }));
  writeFileSync(join(dir, 'package.json'), '{}');
  writeFileSync(join(dir, 'stryker.config.json'), '{"testRunner":"command"}');
  return dir;
}

async function go(behaviour) {
  const dir = setup();
  const reportPath = join(dir, 'out', 'report.json');
  mkdirSync(join(dir, 'out'));
  const eventsFile = join(dir, 'events.ndjson');
  const importCore = async () => ({
    Stryker: class {
      async runMutationTest() { await behaviour(reportPath); }
    },
  });
  try {
    const code = await run({ workspace: dir, params: { reportPath, eventsFile }, env: {}, importCore });
    const events = existsSync(eventsFile) ? readFileSync(eventsFile, 'utf8').trim().split('\n').filter(Boolean).map((l) => JSON.parse(l)) : [];
    return { code, events, reportExists: existsSync(reportPath), dir };
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

const types = (r) => r.events.map((e) => e.type);

test('a crash after the report was written still emits runFinished with a warning', async () => {
  const r = await go(async (p) => { writeFileSync(p, JSON.stringify(goodReport)); throw new Error('boom'); });
  assert.equal(r.code, 1);
  assert.deepEqual(types(r), ['warning', 'runFinished']);
  assert.equal(r.events[1].partial, true);
  assert.match(r.events[0].message, /boom/);
});

test('a crash with no report gives a warning and no runFinished', async () => {
  const r = await go(async () => { throw new Error('boom'); });
  assert.equal(r.code, 1);
  assert.deepEqual(types(r), ['warning']);
});

test('a clean exit without a report gives a warning and a partial runFinished', async () => {
  const r = await go(async () => {});
  assert.equal(r.code, 1);
  assert.deepEqual(types(r), ['warning', 'runFinished']);
  const finished = r.events[1];
  assert.equal(finished.partial, true);
  assert.match(finished.error, /no usable report/);
  assert.equal(finished.partialReason, finished.error);
});

test('a failing dry run gives runFinished with error and no report', async () => {
  const r = await go(async () => { throw new Error('There were failed tests in the initial test run.'); });
  assert.equal(r.code, 1);
  assert.deepEqual(types(r), ['runFinished']);
  assert.match(r.events[0].error, /initial test run/);
  assert.equal(r.events[0].report, undefined);
  assert.equal(r.reportExists, false);
});

test('a stale report from an earlier run is not mistaken for this run', async () => {
  const dir = setup();
  const reportPath = join(dir, 'report.json');
  writeFileSync(reportPath, JSON.stringify(goodReport));
  const importCore = async () => ({ Stryker: class { async runMutationTest() { throw new Error('boom'); } } });
  try {
    await run({ workspace: dir, params: { reportPath, eventsFile: join(dir, 'e.ndjson') }, env: {}, importCore });
    assert.ok(!readFileSync(join(dir, 'e.ndjson'), 'utf8').includes('runFinished'));
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('an empty plan gives a valid empty report and runFinished', async () => {
  const r = await go(async (p) => { writeFileSync(p, JSON.stringify({ schemaVersion: '2', files: {} })); });
  assert.equal(r.code, 0);
  assert.deepEqual(types(r), ['runFinished']);
});

test('a failure that merely mentions a dry run is a warning, not a dry-run runFinished', async () => {
  const r = await go(async () => { throw new Error('plugin said dry run is slow'); });
  assert.equal(r.code, 1);
  assert.deepEqual(types(r), ['warning']);
});

test('the other core initial-run failure is a runFinished with error', async () => {
  const r = await go(async () => { throw new Error('Something went wrong in the initial test run'); });
  assert.deepEqual(types(r), ['runFinished']);
});

test('a missing package in core becomes a BROKEN_INSTALL warning and no runFinished', async () => {
  const r = await go(async () => { throw new Error("Cannot find package 'semver' imported from /x/stryker-cli.js"); });
  assert.equal(r.code, 1);
  assert.deepEqual(types(r), ['warning']);
  assert.match(r.events[0].message, /^BROKEN_INSTALL: StrykerJS is installed but incomplete \(missing semver\)/);
});
