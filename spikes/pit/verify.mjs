// Spike check: PIT events against PIT's XML report and the report-schema document.
// Usage: node verify.mjs [outDir] [--partial]
//   outDir defaults to build/pit-out; mutations.xml is read from build/reports/pitest.
//   --partial: the run was killed, so there is no runFinished and no report; planned mutants
//   without a result are shown as the controller would (RuntimeError, partial run).
import fs from 'node:fs';
import Ajv from 'ajv';

const args = process.argv.slice(2);
const partial = args.includes('--partial');
const outDir = args.find((a) => !a.startsWith('--')) ?? 'build/pit-out';
const events = fs.readFileSync(`${outDir}/events.ndjson`, 'utf8').trim().split('\n').map((l) => JSON.parse(l));

const planned = new Map();
const tested = new Map();
const batches = new Map();
for (const e of events) {
  if (e.type === 'planReady') for (const { file, mutant } of e.mutants) planned.set(mutant.id, { file, mutant });
  if (e.type === 'mutantTested') {
    if (tested.has(e.mutant.id)) throw new Error(`duplicate mutantTested ${e.mutant.id}`);
    tested.set(e.mutant.id, e);
    const b = batches.get(e.batch) ?? { t: e.t, classes: new Set(), n: 0 };
    b.classes.add(e.mutant.pit.class.split('$')[0]);
    b.n++;
    batches.set(e.batch, b);
  }
}
const problems = [];
const counts = (xs) => xs.reduce((m, x) => ((m[x] = (m[x] ?? 0) + 1), m), {});

if (partial) {
  const shown = [...planned.values()].map(({ mutant }) => tested.get(mutant.id)?.mutant.status ?? 'RuntimeError');
  console.log(JSON.stringify({
    partial: true,
    runFinished: events.some((e) => e.type === 'runFinished'),
    planned: planned.size,
    tested: tested.size,
    shownAs: counts(shown),
  }, null, 1));
  process.exit(0);
}

// PIT's XML report, the reference for "every mutant in PIT's final report".
const xml = fs.readFileSync('build/reports/pitest/mutations.xml', 'utf8');
const unescape = (s) => s.replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&').replace(/&quot;/g, '"').replace(/&apos;/g, "'");
const tag = (m, t) => unescape((m.match(new RegExp(`<${t}>(.*?)</${t}>`)) ?? [])[1] ?? '');
const xmlMutants = [...xml.matchAll(/<mutation [^>]*status='(\w+)'[^>]*>(.*?)<\/mutation>/g)].map(([, status, body]) => {
  const indexes = [...tag(body, 'indexes').matchAll(/<index>(\d+)<\/index>/g)].map((m) => m[1]).join('_');
  const mutator = tag(body, 'mutator').split('.').at(-1);
  return { status, id: `${tag(body, 'mutatedClass')}#${tag(body, 'mutatedMethod')}${tag(body, 'methodDescription')}@${indexes}:${mutator}` };
});
for (const m of xmlMutants) {
  const e = tested.get(m.id);
  if (!e) problems.push(`${m.id}: in XML, no mutantTested event`);
  else if (e.mutant.pit.status !== m.status) problems.push(`${m.id}: event ${e.mutant.pit.status} != XML ${m.status}`);
}
const xmlIds = new Set(xmlMutants.map((m) => m.id));
for (const id of tested.keys()) if (!xmlIds.has(id)) problems.push(`${id}: event without XML entry`);
for (const id of planned.keys()) if (!tested.has(id)) problems.push(`${id}: planned, never tested`);

// The report-schema document: schema validation, ids and statuses equal to the events.
const finished = events.at(-1);
if (finished.type !== 'runFinished') problems.push('last event is not runFinished');
const report = JSON.parse(fs.readFileSync(finished.report, 'utf8'));
const schema = JSON.parse(fs.readFileSync('node_modules/mutation-testing-report-schema/dist/src/mutation-testing-report-schema.json', 'utf8'));
const ajv = new Ajv({ strict: false, allErrors: true });
const valid = ajv.validate(schema, report);
const reportMutants = Object.entries(report.files).flatMap(([file, f]) => f.mutants.map((m) => ({ file, m, lines: f.source.split('\n') })));
for (const { file, m, lines } of reportMutants) {
  const e = tested.get(m.id);
  if (!e) problems.push(`${m.id}: in report, no event`);
  else if (e.mutant.status !== m.status || e.file !== file) problems.push(`${m.id}: report differs from event`);
  const text = lines[m.location.start.line - 1] ?? '';
  if (m.location.start.column !== 1 || m.location.end.column !== text.length + 1 || !text.trim()) {
    problems.push(`${m.id}: not a whole, non-blank line (${file}:${m.location.start.line})`);
  }
}

// Two mutants of one mutator on one line must keep distinct ids.
const sameLine = new Map();
for (const { file, m } of reportMutants) {
  const k = `${file}:${m.location.start.line}:${m.mutatorName}`;
  sameLine.set(k, [...(sameLine.get(k) ?? []), m.id]);
}
const collisions = [...sameLine.values()].filter((ids) => ids.length > 1);
const collidingIds = collisions.flat();
if (new Set(collidingIds).size !== collidingIds.length) problems.push('same-line mutants share an id');

// Mutants in Kotlin compiler-generated code (heuristic over method name, class and description).
const generated = (m) => {
  const method = m.pit.method;
  if (/^component\d+$|^copy(\$default)?$|\$default$|^(equals|hashCode|toString)$/.test(method)) return 'data-class or default-args method';
  if (/\$WhenMappings$|\$Companion$/.test(m.pit.class)) return 'synthetic class';
  if (/kotlin\/jvm\/internal\/Intrinsics/.test(m.description)) return 'Intrinsics null check';
  return null;
};
const generatedKinds = counts(reportMutants.map(({ m }) => generated(m)).filter(Boolean));
const generatedTotal = Object.values(generatedKinds).reduce((a, b) => a + b, 0);

const batchList = [...batches.values()];
console.log(JSON.stringify({
  planned: planned.size,
  tested: tested.size,
  xmlMutants: xmlMutants.length,
  reportMutants: reportMutants.length,
  schemaValid: valid,
  schemaErrors: valid ? [] : ajv.errors.slice(0, 5),
  statuses: counts(reportMutants.map(({ m }) => m.status)),
  pitStatuses: counts(reportMutants.map(({ m }) => m.pit.status)),
  batches: batchList.length,
  batchesSpanningSeveralClasses: batchList.filter((b) => b.classes.size > 1).length,
  largestBatch: Math.max(...batchList.map((b) => b.n)),
  liveSpanMs: batchList.at(-1).t - batchList[0].t,
  sameLineSameMutatorGroups: collisions.length,
  generated: { total: generatedTotal, share: +(generatedTotal / reportMutants.length).toFixed(3), kinds: generatedKinds },
  testsCompletedZero: reportMutants.filter(({ m }) => m.testsCompleted === 0 && m.status !== 'NoCoverage').length,
  problems: problems.slice(0, 20),
  problemCount: problems.length,
}, null, 1));
process.exitCode = problems.length || !valid ? 1 : 0;
