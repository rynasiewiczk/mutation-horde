import { test } from 'node:test';
import assert from 'node:assert/strict';
import { applyIgnores, commentLine, negatedPatterns, parseIgnoreRules } from '../src/ignores.mjs';
import { buildRun } from '../src/config.mjs';

const rulesOf = (rules) => parseIgnoreRules(JSON.stringify({ rules })).rules;
const loc = (line, column = 1) => ({ start: { line, column }, end: { line, column: column + 1 } });
const mutant = (id, status, extra = {}) => ({ id: String(id), mutatorName: 'ArithmeticOperator', replacement: '-', location: loc(1), status, ...extra });
const reportOf = (files) => ({ files });

test('a path rule without mutators becomes a ! pattern in mutate', () => {
  const { rules } = parseIgnoreRules(JSON.stringify({ rules: [{ path: 'src/ignored.js', reason: 'r' }, { call: 'Math.max', reason: 'c' }, { path: 'src/x.js', mutators: ['A*'], reason: 'm' }] }));
  assert.deepEqual(negatedPatterns(rules), ['!src/ignored.js']);
  const { options } = buildRun({ coreVersion: '10.1.1', params: { reportPath: '/r.json', pluginPath: '/p.mjs', ruleNegations: negatedPatterns(rules) } });
  assert.ok(options.mutate.includes('!src/ignored.js'));
  assert.ok(options.mutate.length > 1);
});

test('a path rule relabels mutants Stryker still reports and names the rule', () => {
  const rules = rulesOf([{ path: 'src/a.js', reason: 'generated' }]);
  const report = reportOf({ 'src/a.js': { source: 'x', mutants: [mutant(1, 'Ignored')] } });
  applyIgnores({ report, rules });
  assert.equal(report.files['src/a.js'].mutants[0].statusReason, 'generated (ignored by mutation-ignore.json#0)');
});

test('a mutators rule and a call rule relabel the tested mutant with its tested status and warn once per rule', () => {
  const rules = rulesOf([
    { path: 'src/a.js', mutators: ['Arith*'], reason: 'filtered' },
    { call: 'Math.max', reason: 'calls' },
  ]);
  const source = 'const a = 1 + 2;\nconst b = Math.max(1 + 2, 3);\n';
  const report = reportOf({ 'src/a.js': { source, mutants: [
    mutant(1, 'Survived', { location: loc(1, 13) }),
    mutant(2, 'Killed', { location: loc(2, 22), mutatorName: 'Other' }),
    mutant(3, 'Killed', { location: loc(2, 5), mutatorName: 'Other' }),
  ] } });
  const { warnings } = applyIgnores({ report, rules });
  const [m1, m2, m3] = report.files['src/a.js'].mutants;
  assert.equal(m1.status, 'Ignored');
  assert.equal(m1.statusReason, 'filtered (ignored by mutation-ignore.json#0; tested: Survived)');
  assert.equal(m2.status, 'Ignored');
  assert.match(m2.statusReason, /#1; tested: Killed/);
  assert.equal(m3.status, 'Killed');
  assert.equal(warnings.filter((w) => w.includes('mutation-ignore.json#0')).length, 1);
  assert.equal(warnings.filter((w) => w.includes('mutation-ignore.json#1')).length, 1);
  assert.ok(!('auditVerdict' in m1));
});

test('a rule matching nothing gets a stale warning', () => {
  const rules = rulesOf([{ path: 'src/a.js', mutators: ['Nope'], reason: 'r' }, { path: 'src/gone.js', reason: 'r' }]);
  const report = reportOf({ 'src/a.js': { source: 'x', mutants: [mutant(1, 'Killed')] } });
  const { warnings } = applyIgnores({ report, rules, targets: ['src/a.js'] });
  assert.ok(warnings.some((w) => w.includes('stale ignore rule mutation-ignore.json#0')));
  assert.ok(warnings.some((w) => w.includes('stale ignore rule mutation-ignore.json#1')));
});

test('a Stryker disable mutant names path:line, block and next-line forms', () => {
  const source = ['// Stryker disable next-line all', 'a + b;', '// Stryker disable all', 'c + d;', '// Stryker restore all', 'e + f;'].join('\n');
  assert.equal(commentLine(source, 2), 1);
  assert.equal(commentLine(source, 4), 3);
  assert.equal(commentLine(source, 6), null);
  const report = reportOf({ 'src/a.js': { source, mutants: [mutant(1, 'Ignored', { location: loc(2), statusReason: 'Ignored by disable comment' })] } });
  applyIgnores({ report, rules: [] });
  assert.match(report.files['src/a.js'].mutants[0].statusReason, /src\/a\.js:1/);
});

test('audit tests rule-ignored mutants, maps verdicts and counts comment ignores as unaudited', () => {
  const rules = rulesOf([{ path: 'src/a.js', mutators: ['Arith*'], reason: 'r' }, { path: 'src/b.js', reason: 'p' }]);
  const statuses = ['Killed', 'Survived', 'NoCoverage', 'CompileError', 'RuntimeError', 'Timeout', 'Ignored'];
  const expected = ['noLongerNeeded', 'stillNeeded', 'uncovered', 'inconclusive', 'inconclusive', 'inconclusive', 'inconclusive'];
  const report = reportOf({
    'src/a.js': { source: 'x', mutants: statuses.map((s, i) => mutant(i, s)) },
    'src/c.js': { source: '// Stryker disable all\nx', mutants: [mutant(9, 'Ignored', { location: loc(2), statusReason: 'disabled' })] },
  });
  const { unaudited } = applyIgnores({ report, rules, audit: true });
  const ms = report.files['src/a.js'].mutants;
  assert.deepEqual(ms.map((m) => m.auditVerdict), expected);
  assert.ok(ms.every((m) => m.auditIgnore === 'mutation-ignore.json:path=src/a.js mutators=Arith*'));
  assert.equal(ms[0].status, 'Killed');
  assert.equal(unaudited, 1);
  assert.equal('auditVerdict' in report.files['src/c.js'].mutants[0], false);
});

test('audit id comes from content, not index, and narrowed tests make a survivor inconclusive', () => {
  const a = rulesOf([{ path: 'src/a.js', reason: 'r' }])[0].auditId;
  const b = rulesOf([{ call: 'x', reason: 'r' }, { path: 'src/a.js', reason: 'r' }])[1].auditId;
  assert.equal(a, b);
  const report = reportOf({ 'src/a.js': { source: 'x', mutants: [mutant(1, 'Survived')] } });
  applyIgnores({ report, rules: rulesOf([{ path: 'src/a.js', reason: 'r' }]), audit: true, narrowed: true });
  assert.equal(report.files['src/a.js'].mutants[0].auditVerdict, 'inconclusive');
});

test('a malformed file fails closed and a bad rule is dropped with a warning', () => {
  assert.equal(parseIgnoreRules('nope').malformed, true);
  const r = parseIgnoreRules(JSON.stringify({ rules: [{ path: 'a' }, { path: 'b', reason: 'ok' }] }));
  assert.equal(r.rules.length, 1);
  assert.equal(r.warnings.length, 1);
});

test('a mutant removed by the user excludedMutations stays Ignored and is not named as a comment ignore', () => {
  const reason = 'Ignored because of excluded mutation "StringLiteral"';
  const report = reportOf({ 'src/a.js': { source: 'x', mutants: [mutant(1, 'Ignored', { statusReason: reason })] } });
  const { unaudited } = applyIgnores({ report, rules: [], audit: true });
  assert.equal(report.files['src/a.js'].mutants[0].statusReason, reason);
  assert.equal(unaudited, 0);
});
