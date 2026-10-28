// Spike fake adapter: replays a Stryker report as contract events on stdout,
// one mutant every <delayMs>. Mutants in odd-numbered files get mutantStarted
// first (a sequential tool); the rest go straight to mutantTested (a
// concurrent tool), so the console is exercised both ways.
// Usage: node fake-adapter.mjs <report.json> [delayMs]
import fs from 'node:fs';

const [reportPath, delay = '100'] = process.argv.slice(2);
const report = JSON.parse(fs.readFileSync(reportPath, 'utf8'));
const emit = (e) => process.stdout.write(`##mutation ${JSON.stringify(e)}\n`);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const files = Object.entries(report.files).map(([file, f]) => [file.split('\\').join('/'), f]);
emit({
  type: 'planReady',
  mutants: files.flatMap(([file, f]) =>
    f.mutants.map(({ id, location, mutatorName, replacement }) =>
      ({ file, mutant: { id, location, mutatorName, replacement, status: 'Pending' } }))),
});
console.log('fake adapter: plain output line between events');
for (const [index, [file, f]] of files.entries()) {
  for (const mutant of f.mutants) {
    if (index % 2 === 0) emit({ type: 'mutantStarted', id: mutant.id });
    await sleep(Number(delay));
    emit({ type: 'mutantTested', file, mutant: { ...mutant, statusReason: (mutant.statusReason ?? '').slice(0, 2000) } });
  }
}
emit({ type: 'runFinished', report: reportPath });
