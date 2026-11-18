// Regenerates the golden score fixtures: node golden.mjs <dir with node_modules/mutation-testing-metrics>
// Inputs are the Phase 1 spike reports (StrykerJS, PIT converted to the report schema), trimmed and with
// machine paths removed, plus small edge-case reports. Each <name>.json gets a <name>.metrics.json.
import fs from 'node:fs';
import path from 'node:path';
import { createRequire } from 'node:module';
import { pathToFileURL } from 'node:url';

const [modules, strykerReport, pitReport] = process.argv.slice(2);
const require = createRequire(path.join(path.resolve(modules), 'noop.js'));
const metricsDir = path.join(path.resolve(modules), 'node_modules/mutation-testing-metrics');
const metricsPackage = JSON.parse(fs.readFileSync(path.join(metricsDir, 'package.json'), 'utf8'));
const { calculateMetrics } = await import(pathToFileURL(require.resolve('mutation-testing-metrics')).href);

const write = (name, report) => fs.writeFileSync(`${name}.json`, JSON.stringify(report, null, 1) + '\n');
// Machine paths go: projectRoot, config, and test output (statusReason) that names absolute paths.
const strip = (report) => {
  delete report.projectRoot;
  delete report.config;
  for (const file of Object.values(report.files)) for (const m of file.mutants) if (m.statusReason) m.statusReason = 'test output removed';
  return report;
};

if (strykerReport) write('strykerjs-spike', strip(JSON.parse(fs.readFileSync(strykerReport, 'utf8'))));
if (pitReport) {
  const pit = strip(JSON.parse(fs.readFileSync(pitReport, 'utf8')));
  pit.files = Object.fromEntries(Object.entries(pit.files).slice(0, 4));
  delete pit.testFiles;
  write('pit-spike', pit);
}

const mutant = (id, status, line) => ({
  id, mutatorName: 'M', replacement: 'r' + id, status, location: { start: { line, column: 1 }, end: { line, column: 2 } },
  statusReason: 'reason ' + id, coveredBy: ['t1'], killedBy: status === 'Killed' ? ['t1'] : [], description: 'mutant ' + id,
});
const report = (version, mutants) => ({
  schemaVersion: version, thresholds: { high: 80, low: 60 },
  files: { 'lib/a.dart': { language: 'dart', source: 'a\nb\nc\nd\ne\nf\ng\nh\n', mutants } },
  testFiles: { 'test/a_test.dart': { tests: [{ id: 't1', name: 'a works' }] } },
});
write('only-invalid', report('2', [mutant('1', 'CompileError', 1), mutant('2', 'RuntimeError', 2), mutant('3', 'Ignored', 3)]));
write('no-coverage-free', report('1', [mutant('1', 'Killed', 1), mutant('2', 'Survived', 2), mutant('3', 'Timeout', 3), mutant('4', 'CompileError', 4)]));
write('every-status', report('2', ['Killed', 'Killed', 'Survived', 'NoCoverage', 'Timeout', 'CompileError', 'RuntimeError', 'Ignored'].map((s, i) => mutant(String(i + 1), s, i + 1))));

for (const file of fs.readdirSync('.').filter((f) => f.endsWith('.json') && !f.endsWith('.metrics.json'))) {
  const { metrics } = calculateMetrics(JSON.parse(fs.readFileSync(file, 'utf8')).files);
  fs.writeFileSync(file.replace(/\.json$/, '.metrics.json'), JSON.stringify({ generator: `mutation-testing-metrics ${metricsPackage.version}`, ...metrics }, null, 1) + '\n');
}
