// Spike check: events.ndjson against the final Stryker report.
// Usage: node verify.mjs <events.ndjson> <mutation.json>
import fs from 'node:fs';

const [eventsPath = 'events.ndjson', reportPath = 'reports/mutation/mutation.json'] = process.argv.slice(2);
const events = fs.readFileSync(eventsPath, 'utf8').trim().split('\n').map((l) => JSON.parse(l));
const report = JSON.parse(fs.readFileSync(reportPath, 'utf8'));

const fromReport = new Map();
for (const file of Object.values(report.files)) {
  for (const m of file.mutants) fromReport.set(m.id, m.status);
}
const started = new Map();
const finished = new Map();
for (const e of events) {
  if (e.type === 'mutantStarted') started.set(e.id, (started.get(e.id) ?? 0) + 1);
  if (e.type === 'mutantFinished') finished.set(e.id, e.status);
}
const problems = [];
for (const [id, status] of fromReport) {
  if (started.get(id) !== 1) problems.push(`${id}: started ${started.get(id) ?? 0} times`);
  if (!finished.has(id)) problems.push(`${id}: no finished event`);
  else if (finished.get(id) !== status) problems.push(`${id}: event ${finished.get(id)} != report ${status}`);
}
for (const id of finished.keys()) if (!fromReport.has(id)) problems.push(`${id}: event without report entry`);

const counts = {};
for (const s of fromReport.values()) counts[s] = (counts[s] ?? 0) + 1;
const types = events.map((e) => e.type);
console.log(JSON.stringify({
  reportMutants: fromReport.size,
  finishedEvents: finished.size,
  statuses: counts,
  first: types[0],
  last: types.at(-1),
  liveSpanMs: events.at(-1).t - events[0].t,
  problems,
}, null, 1));
process.exitCode = problems.length ? 1 : 0;
