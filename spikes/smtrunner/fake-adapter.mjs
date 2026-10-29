// Spike fake adapter: replays a Stryker report as contract events appended to
// <eventsFile> (JSON Lines), one mutant every <delayMs>; stdout carries only plain
// tool output. Mutants in even-indexed files get mutantStarted first (a sequential
// tool); the rest go straight to mutantTested (a concurrent tool).
// Usage: node fake-adapter.mjs <report.json> <eventsFile> [delayMs] [--only id,id] [--synthetic N]
//   --only       replay just these mutant ids (Rerun Failed)
//   --synthetic  ignore the report's mutants; generate N over 100 files (tree load test)
import fs from 'node:fs';

const args = process.argv.slice(2);
const flag = (name) => {
  const i = args.indexOf(name);
  return i < 0 ? undefined : args.splice(i, 2)[1];
};
const only = flag('--only')?.split(',');
const synthetic = Number(flag('--synthetic') ?? 0);
const [reportPath, eventsFile, delay = '100'] = args;
fs.writeFileSync(eventsFile, '');
const emit = (e) => fs.appendFileSync(eventsFile, `${JSON.stringify(e)}\n`);
const sleep = (ms) => (ms > 0 ? new Promise((r) => setTimeout(r, ms)) : Promise.resolve());

const statuses = ['Killed', 'Survived', 'Killed', 'NoCoverage', 'Timeout', 'Killed', 'CompileError'];
const generate = (n) =>
  Array.from({ length: 100 }, (_, f) => [
    `lib/synthetic/file_${f}.dart`,
    {
      mutants: Array.from({ length: Math.ceil(n / 100) }, (_, i) => ({
        id: `s${f}_${i}`,
        mutatorName: 'Synthetic',
        replacement: `x${i}`,
        status: statuses[(f + i) % statuses.length],
        location: { start: { line: i + 1, column: 1 }, end: { line: i + 1, column: 2 } },
      })),
    },
  ]);

const report = JSON.parse(fs.readFileSync(reportPath, 'utf8'));
const files = (synthetic ? generate(synthetic) : Object.entries(report.files))
  .map(([file, f]) => [file.split('\\').join('/'), { mutants: f.mutants.filter((m) => !only || only.includes(m.id)) }])
  .filter(([, f]) => f.mutants.length);

emit({
  type: 'planReady',
  mutants: files.flatMap(([file, f]) =>
    f.mutants.map(({ id, location, mutatorName, replacement }) =>
      ({ file, mutant: { id, location, mutatorName, replacement, status: 'Pending' } }))),
});
console.log(`fake adapter: ${files.reduce((n, [, f]) => n + f.mutants.length, 0)} mutants, events -> ${eventsFile}`);
for (const [index, [file, f]] of files.entries()) {
  for (const mutant of f.mutants) {
    if (index % 2 === 0) emit({ type: 'mutantStarted', id: mutant.id });
    await sleep(Number(delay));
    emit({ type: 'mutantTested', file, mutant: { ...mutant, statusReason: (mutant.statusReason ?? '').slice(0, 2000) } });
  }
}
console.log('fake adapter: done');
emit({ type: 'runFinished', report: reportPath });
