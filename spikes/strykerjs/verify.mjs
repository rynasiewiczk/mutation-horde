// Spike check: events.ndjson against the final Stryker report.
// Usage: node verify.mjs <events.ndjson> <mutation.json>
import fs from 'node:fs';

const [eventsPath = 'events.ndjson', reportPath = 'reports/mutation/mutation.json'] = process.argv.slice(2);
const events = fs.readFileSync(eventsPath, 'utf8').trim().split('\n').map((l) => JSON.parse(l));
const report = JSON.parse(fs.readFileSync(reportPath, 'utf8'));

const fromReport = new Map();
for (const [file, data] of Object.entries(report.files)) {
  for (const m of data.mutants) fromReport.set(m.id, { status: m.status, file });
}
const tested = events.filter((e) => e.type === 'mutantTested');
const byId = new Map(tested.map((e) => [e.id, e]));
const problems = [];
for (const [id, r] of fromReport) {
  const e = byId.get(id);
  if (!e) problems.push(`${id}: no mutantTested event`);
  else if (e.status !== r.status) problems.push(`${id}: event ${e.status} != report ${r.status}`);
}
if (byId.size !== tested.length) problems.push('duplicate mutantTested ids');
const bad = tested.filter((e) => e.file.includes(String.fromCharCode(92)) || /^([A-Za-z]:|\/)/.test(e.file));
if (bad.length) problems.push(`${bad.length} non workspace-relative paths`);
const types = events.map((e) => e.type);
const plan = events.find((e) => e.type === 'planReady');
if (plan?.mutants !== fromReport.size) problems.push(`planReady ${plan?.mutants} != report ${fromReport.size}`);
console.log(JSON.stringify({
  reportMutants: fromReport.size,
  mutantTestedEvents: tested.length,
  mutantStarted: types.filter((t) => t === 'mutantStarted').length,
  first: types[0], last: types.at(-1), problems,
}, null, 1));
process.exitCode = problems.length ? 1 : 0;
