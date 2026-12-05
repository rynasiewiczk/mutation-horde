import { test } from 'node:test';
import assert from 'node:assert/strict';
import { cpSync, existsSync, mkdtempSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { run } from '../src/run.mjs';

const FIXTURE = fileURLToPath(new URL('./fixture', import.meta.url));
const installed = existsSync(join(FIXTURE, 'node_modules', '@stryker-mutator', 'core'));

test('the stryker-js marker is read back by StrykerJS and named path:line', { skip: !installed, timeout: 240000 }, async () => {
  const work = mkdtempSync(join(tmpdir(), 'strykerjs-fixture-'));
  try {
    cpSync(FIXTURE, work, { recursive: true, filter: (s) => !/node_modules|reports|\.stryker-tmp/.test(s) });
    symlinkSync(join(FIXTURE, 'node_modules'), join(work, 'node_modules'), 'junction');
    writeFileSync(join(work, 'mutation-ignore.json'), JSON.stringify({ rules: [] }));
    const file = join(work, 'src', 'math.js');
    writeFileSync(file, readFileSync(file, 'utf8').replace(
      '  return age >= 18;',
      '  // Stryker disable next-line EqualityOperator: covered elsewhere\n  return age >= 18;',
    ));
    const reportPath = join(work, 'out', 'report.json');
    const eventsFile = join(work, 'events.ndjson');
    await run({ workspace: work, params: { reportPath, eventsFile, target: 'src/math.js' }, env: {} });
    const report = JSON.parse(readFileSync(reportPath, 'utf8'));
    const ignored = report.files['src/math.js'].mutants.filter((m) => m.status === 'Ignored' && m.mutatorName === 'EqualityOperator');
    assert.ok(ignored.length > 0);
    assert.ok(ignored.every((m) => /src\/math\.js:10/.test(m.statusReason)), JSON.stringify(ignored[0]));
  } finally {
    rmSync(work, { recursive: true, force: true });
  }
});

async function runFixture({ rules, target, env = {}, edit }) {
  const work = mkdtempSync(join(tmpdir(), 'strykerjs-fixture-'));
  try {
    cpSync(FIXTURE, work, { recursive: true, filter: (s) => !/node_modules|reports|\.stryker-tmp/.test(s) });
    symlinkSync(join(FIXTURE, 'node_modules'), join(work, 'node_modules'), 'junction');
    writeFileSync(join(work, 'mutation-ignore.json'), JSON.stringify({ rules }));
    const reportPath = join(work, 'out', 'report.json');
    const eventsFile = join(work, 'events.ndjson');
    await run({ workspace: work, params: { reportPath, eventsFile, target }, env });
    return {
      report: JSON.parse(readFileSync(reportPath, 'utf8')),
      events: readFileSync(eventsFile, 'utf8').trim().split('\n').map((l) => JSON.parse(l)),
    };
  } finally {
    rmSync(work, { recursive: true, force: true });
  }
}

test('mutators outside an include selection are dropped from the report and the events', { skip: !installed, timeout: 240000 }, async () => {
  const { report, events } = await runFixture({
    rules: [],
    target: 'src/math.js',
    env: { MUTATION_MUTATORS: JSON.stringify({ include: ['ArithmeticOperator'] }) },
  });
  const names = new Set(report.files['src/math.js'].mutants.map((m) => m.mutatorName));
  assert.deepEqual([...names], ['ArithmeticOperator']);
  const planned = events.filter((e) => e.type === 'planReady').flatMap((e) => e.mutants.map((m) => m.mutant.mutatorName));
  const tested = events.filter((e) => e.type === 'mutantTested').map((e) => e.mutant.mutatorName);
  assert.ok(planned.length > 0 && tested.length > 0);
  assert.ok([...planned, ...tested].every((n) => n === 'ArithmeticOperator'));
  assert.ok(!report.files['src/math.js'].mutants.some((m) => /excluded mutation/.test(m.statusReason ?? '')));
  assert.equal(events.at(-1).unaudited, undefined);
});

test('a path rule without mutators leaves the file with no mutants and warns with the count', { skip: !installed, timeout: 240000 }, async () => {
  const { report, events } = await runFixture({
    rules: [{ path: 'src/ignored.js', reason: 'generated' }],
    target: 'src/math.js,src/ignored.js',
  });
  assert.ok(report.files['src/math.js'].mutants.length > 0);
  assert.equal(report.files['src/ignored.js'], undefined);
  const warning = events.find((e) => e.type === 'warning' && /excluded by path rules/.test(e.message));
  assert.match(warning.message, /^strykerjs: 1 file\(s\) are excluded/);
});
