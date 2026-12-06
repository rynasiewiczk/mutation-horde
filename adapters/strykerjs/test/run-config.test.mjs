import { test } from 'node:test';
import assert from 'node:assert/strict';
import { buildRun, checkCore, excludedMutators } from '../src/config.mjs';
import { mutatorsFor } from '../src/describe.mjs';
import { filterUserConfig } from '../src/user-config.mjs';

const params = { reportPath: '/w/reports/mutation.json', pluginPath: '/adapter/events-reporter.mjs' };
const build = (extra = {}) => buildRun({ coreVersion: '10.1.1', params, ...extra });

test('json reporter is forced and fileName equals the report path', () => {
  const { options } = build({ userConfig: { reporters: ['html'], jsonReporter: { fileName: 'x.json' } } });
  assert.deepEqual(options.reporters, ['json', 'controller-events']);
  assert.equal(options.jsonReporter.fileName, params.reportPath);
});

test('timeout seconds map to timeoutMS and timeoutFactor is forced to 1 with a warning', () => {
  const { options, warnings } = build({ params: { ...params, timeout: 7 }, userConfig: { timeoutFactor: 3, timeoutMS: 1 } });
  assert.equal(options.timeoutMS, 7000);
  assert.equal(options.timeoutFactor, 1);
  assert.equal(warnings.filter((w) => w.includes('timeoutFactor')).length, 1);
});

test('jobs map to concurrency and target files map to mutate', () => {
  const { options } = build({ params: { ...params, jobs: '3', target: 'src/a.js,src/b.ts,lib' } });
  assert.equal(options.concurrency, 3);
  assert.deepEqual(options.mutate.slice(0, 2), ['src/a.js', 'src/b.ts']);
  assert.match(options.mutate[2], /^lib\/\*\*\//);
});

test('user ! patterns of mutate are kept after the targets', () => {
  const { options } = build({ params: { ...params, target: 'src/a.js' }, userConfig: { mutate: ['src/**/*.js', '!src/gen.js'] } });
  assert.deepEqual(options.mutate, ['src/a.js', '!src/gen.js']);
});

test('tests map to testFiles only for vitest', () => {
  const p = { ...params, tests: 'test/a.test.js;test/b.test.js' };
  assert.deepEqual(build({ params: p, userConfig: { testRunner: 'vitest' } }).options.testFiles, ['test/a.test.js', 'test/b.test.js']);
  assert.equal(build({ params: p, userConfig: { testRunner: 'jest' } }).options.testFiles, undefined);
  assert.equal(build({ params: p, userConfig: { testRunner: 'command' } }).options.testFiles, undefined);
});

for (const runner of ['vitest', 'jest', 'mocha']) {
  test(`disableBail is forced for ${runner}`, () => {
    assert.equal(build({ userConfig: { testRunner: runner, disableBail: false } }).options.disableBail, true);
  });
}
test('disableBail is not forced under the command runner', () => {
  assert.equal(build({ userConfig: { testRunner: 'command' } }).options.disableBail, undefined);
});

test('inPlace true is refused, incremental is dropped', () => {
  const refused = build({ userConfig: { inPlace: true } });
  assert.ok(refused.refusal);
  assert.equal(refused.options, undefined);
  const { options, warnings } = build({ userConfig: { incremental: true } });
  assert.equal(options.incremental, false);
  assert.equal(warnings.filter((w) => w.includes('incremental')).length, 1);
});

test('ignorers and ignoreStatic are dropped with one warning each', () => {
  const { options, warnings } = build({ userConfig: { ignorers: ['x'], ignoreStatic: true } });
  assert.equal(options.ignorers, undefined);
  assert.equal(options.ignoreStatic, undefined);
  assert.equal(warnings.filter((w) => w.includes("'ignorers'")).length, 1);
  assert.equal(warnings.filter((w) => w.includes("'ignoreStatic'")).length, 1);
});

test('allowlist keeps runner options and drops the rest with one warning per key', () => {
  const { config, warnings } = filterUserConfig({
    testRunner: 'vitest', checkers: ['typescript'], tsconfigFile: 't.json', vitest: { configFile: 'v.js' },
    ignorePatterns: ['dist'], reporters: ['html'], thresholds: { break: 50 }, dashboard: {}, allowEmpty: true,
    logLevel: 'debug', plugins: ['@stryker-mutator/vitest-runner', './evil.js'], mutator: { plugins: ['p'] },
    somethingNew: 1,
  });
  assert.deepEqual(Object.keys(config).sort(), ['checkers', 'ignorePatterns', 'plugins', 'testRunner', 'tsconfigFile', 'vitest']);
  assert.deepEqual(config.plugins, ['@stryker-mutator/vitest-runner']);
  const dropped = ['reporters', 'thresholds', 'dashboard', 'allowEmpty', 'plugins', 'mutator.plugins', 'somethingNew'];
  for (const key of dropped) assert.equal(warnings.filter((w) => w.includes(`'${key}'`)).length, 1, key);
  assert.equal(warnings.length, dropped.length);
});

test('coverageAnalysis off is forced to perTest with a warning', () => {
  const { config, warnings } = filterUserConfig({ coverageAnalysis: 'off' });
  assert.equal(config.coverageAnalysis, 'perTest');
  assert.equal(warnings.length, 1);
  assert.equal(filterUserConfig({ coverageAnalysis: 'all' }).config.coverageAnalysis, 'all');
});

test('excludedMutations of the user merge with the selection complement, one warning each', () => {
  const { options, warnings } = build({
    userConfig: { mutator: { excludedMutations: ['Regex'] } },
    selection: { include: ['Arithmetic*'] },
  });
  assert.ok(options.mutator.excludedMutations.includes('Regex'));
  assert.ok(!options.mutator.excludedMutations.includes('ArithmeticOperator'));
  assert.equal(warnings.filter((w) => w.includes("'Regex'")).length, 1);
});

test('mutator include becomes an exclusion complement, exclude wins, unmatched glob warns', () => {
  const all = mutatorsFor('10.1.1');
  const { excluded, warnings } = excludedMutators({ include: ['Arithmetic*', 'Logical*', 'Nope*'], exclude: ['Logical*'] }, all);
  assert.deepEqual(all.filter((m) => !excluded.includes(m)), ['ArithmeticOperator']);
  assert.deepEqual(warnings, ["mutator glob 'Nope*' matches no mutator"]);
  assert.deepEqual(excludedMutators(undefined, all).excluded, []);
  assert.deepEqual(excludedMutators({ exclude: ['Regex'] }, all).excluded, ['Regex']);
});

test('core 10.0.0 warns, 11.x warns and is refused, 10.1.1 is silent', () => {
  assert.deepEqual(checkCore('10.1.1'), { warnings: [] });
  const minor = checkCore('10.0.0');
  assert.equal(minor.warnings.length, 1);
  assert.equal(minor.refusal, undefined);
  const next = checkCore('11.2.0');
  assert.equal(next.warnings.length, 1);
  assert.ok(next.refusal);
  assert.ok(buildRun({ coreVersion: '11.2.0', params }).refusal);
});

test('default mutate is read from the core schema and kept whole when a negation is added', () => {
  const defaults = ['a/**', '!a/**/__tests__/**'];
  const { options } = build({ params: { ...params, ruleNegations: ['!src/x.js'] }, defaultMutate: defaults });
  assert.deepEqual(options.mutate, [...defaults, '!src/x.js']);
  const fallback = build({ params: { ...params, ruleNegations: ['!src/x.js'] } }).options.mutate;
  assert.equal(fallback.length, 3);
  assert.match(fallback[0], /html\|vue\|svelte/);
  assert.match(fallback[1], /^!\{src,lib\}\/\*\*\/__tests__/);
});

test('a directory target excludes spec, test and __tests__ files', () => {
  const { options } = build({ params: { ...params, target: 'lib/' } });
  assert.equal(options.mutate[0], 'lib/**/!(*.+(s|S)pec|*.+(t|T)est).+(cjs|mjs|js|ts|mts|cts|jsx|tsx)');
  assert.ok(options.mutate.includes('!lib/**/__tests__/**'));
});

test('the user mutate positives are dropped with one warning', () => {
  const { warnings } = filterUserConfig({ mutate: ['src/**/*.js', '!src/gen.js'] });
  assert.equal(warnings.filter((w) => w.includes("'mutate'")).length, 1);
  assert.equal(filterUserConfig({ mutate: ['!src/gen.js'] }).warnings.length, 0);
});

test('without a controller timeout Stryker keeps its 1.5 factor', () => {
  assert.equal(build().options.timeoutFactor, 1.5);
  assert.equal(build().options.timeoutMS, undefined);
});

test('invalid jobs and timeout are dropped with a warning instead of NaN', () => {
  const { options, warnings } = build({ params: { ...params, jobs: 'abc', timeout: 'x' }, userConfig: { testRunner: 'vitest' } });
  assert.equal(options.concurrency, undefined);
  assert.equal(options.timeoutMS, undefined);
  assert.equal(options.timeoutFactor, 1.5);
  assert.equal(warnings.length, 2);
});

test('buildRun reports the mutators the selection excluded', () => {
  const { excluded } = build({ selection: { include: ['ArithmeticOperator'] } });
  assert.ok(excluded.length > 0 && !excluded.includes('ArithmeticOperator'));
});

test('a real runner is named explicitly in the default plugins (pnpm strict layout)', () => {
  const { options } = build({ userConfig: { testRunner: 'vitest' } });
  assert.deepEqual(options.plugins, ['@stryker-mutator/*', '@stryker-mutator/vitest-runner', params.pluginPath]);
});

test('the command runner keeps only the glob; user plugins win over the default', () => {
  assert.deepEqual(build({ userConfig: { testRunner: 'command' } }).options.plugins, ['@stryker-mutator/*', params.pluginPath]);
  const { options } = build({ userConfig: { testRunner: 'vitest', plugins: ['@stryker-mutator/vitest-runner'] } });
  assert.deepEqual(options.plugins, ['@stryker-mutator/vitest-runner', params.pluginPath]);
});

test('a missing testRunner warns once; a configured one does not', () => {
  assert.equal(build({ userConfig: {} }).warnings.filter((w) => w.includes("'testRunner'")).length, 1);
  assert.equal(build({ userConfig: { testRunner: 'mocha' } }).warnings.filter((w) => w.includes("'testRunner'")).length, 0);
});
