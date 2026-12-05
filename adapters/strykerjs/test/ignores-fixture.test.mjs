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
