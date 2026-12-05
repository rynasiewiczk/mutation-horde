import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createReporter, strykerPlugins } from '../src/events-reporter.mjs';
import { toWorkspacePath } from '../src/paths.mjs';
import { mapStatus, toMutantResult } from '../src/statuses.mjs';
import { normalizeReport } from '../src/run.mjs';

const location = { start: { line: 2, column: 3 }, end: { line: 2, column: 6 } };

test('every Stryker outcome maps and Pending becomes RuntimeError', () => {
  for (const s of ['Killed', 'Survived', 'NoCoverage', 'Timeout', 'CompileError', 'RuntimeError', 'Ignored']) {
    assert.equal(mapStatus(s), s);
  }
  assert.equal(mapStatus('Pending'), 'RuntimeError');
  assert.equal(mapStatus(undefined), 'RuntimeError');
});

test('absolute Windows and POSIX paths are rebased to workspace-relative /', () => {
  assert.equal(toWorkspacePath('C:\\proj\\app', 'C:\\proj\\app\\src\\a.js'), 'src/a.js');
  assert.equal(toWorkspacePath('C:/proj/app', 'c:/proj/app/src/a.js'), 'src/a.js');
  assert.equal(toWorkspacePath('/w/app', '/w/app/src/a.js'), 'src/a.js');
  assert.equal(toWorkspacePath('/w/app', 'src\\a.js'), 'src/a.js');
  assert.equal(toWorkspacePath('/w/app', './src/a.js'), 'src/a.js');
});

test('reporter emits planReady and mutantTested only, agreeing with the report mutant', () => {
  const dir = mkdtempSync(join(tmpdir(), 'ev-'));
  const eventsFile = join(dir, 'events.ndjson');
  const reporter = createReporter({ eventsFile, workspace: 'C:/proj/app' });
  const m = { id: '4', fileName: 'C:\\proj\\app\\src\\a.js', location, mutatorName: 'ArithmeticOperator', replacement: '-', status: 'Killed', killedBy: ['t1'] };
  reporter.onMutationTestingPlanReady({ mutantPlans: [{ plan: 'Run', mutant: { ...m, location: { start: { line: 1, column: 2 }, end: { line: 1, column: 5 } }, status: undefined } }] });
  reporter.onMutantTested(m);
  const events = readFileSync(eventsFile, 'utf8').trim().split('\n').map((l) => JSON.parse(l));
  assert.deepEqual(events.map((e) => e.type), ['planReady', 'mutantTested']);
  assert.equal(events[0].mutants[0].mutant.status, 'Pending');
  assert.equal(events[0].mutants[0].file, 'src/a.js');
  assert.deepEqual(events[0].mutants[0].mutant.location, { start: { line: 2, column: 3 }, end: { line: 2, column: 6 } });
  assert.equal(events[1].file, 'src/a.js');
  const { report } = normalizeReport({ files: { 'C:\\proj\\app\\src\\a.js': { source: 'x', mutants: [{ ...toMutantResult(m) }] } } }, { workspace: 'C:/proj/app', testRunner: 'vitest' });
  assert.deepEqual(events[1].mutant, report.files['src/a.js'].mutants[0]);
  assert.ok(!events.some((e) => e.type === 'mutantStarted'));
});

test('reporter plugin is a Reporter named controller-events', () => {
  assert.deepEqual(strykerPlugins.map((p) => [p.kind, p.name]), [['Reporter', 'controller-events']]);
});

test('normalizeReport rebases keys, turns leftover Pending into RuntimeError and counts them', () => {
  const report = {
    schemaVersion: '2',
    files: { 'C:\\w\\src\\a.js': { language: 'javascript', source: 'x', mutants: [
      { id: 1, mutatorName: 'X', replacement: 'y', location, status: 'Pending' },
      { id: 2, mutatorName: 'X', replacement: 'y', location, status: 'Survived' },
    ] } },
  };
  const { report: out, pending } = normalizeReport(report, { workspace: 'C:/w', testRunner: 'vitest' });
  assert.deepEqual(Object.keys(out.files), ['src/a.js']);
  assert.deepEqual(out.files['src/a.js'].mutants.map((m) => m.status), ['RuntimeError', 'Survived']);
  assert.equal(pending, 1);
  assert.equal(out.files['src/a.js'].mutants[0].id, '1');
});

test('testFiles are kept with a real runner and absent under the command runner', () => {
  const report = { files: {}, testFiles: { 'C:\\w\\test\\a.test.js': { tests: [{ id: '0', name: 'a' }] } } };
  const real = normalizeReport(report, { workspace: 'C:/w', testRunner: 'vitest' }).report;
  assert.deepEqual(Object.keys(real.testFiles), ['test/a.test.js']);
  assert.equal(normalizeReport(report, { workspace: 'C:/w', testRunner: 'command' }).report.testFiles, undefined);
});
