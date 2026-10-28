// Spike: drive `stryker serve stdio` over the Mutation Server Protocol and
// compare its streamed results with a reporter-plugin run's final report.
// Usage: node msp-probe.mjs <reporter-run report.json>
import { spawn } from 'node:child_process';
import fs from 'node:fs';

const reportPath = process.argv[2] ?? 'reports/reporter-run.json';
const child = spawn(process.execPath,
  ['node_modules/@stryker-mutator/core/bin/stryker.js', 'serve', 'stdio'],
  { stdio: ['pipe', 'pipe', 'pipe'] });
fs.writeFileSync('msp-stderr.log', '');
child.stderr.on('data', (d) => fs.appendFileSync('msp-stderr.log', d));

let nextId = 1;
const pending = new Map();
const progress = [];
let buffer = Buffer.alloc(0);
child.stdout.on('data', (data) => {
  buffer = Buffer.concat([buffer, data]);
  for (;;) {
    const sep = buffer.indexOf('\r\n\r\n');
    if (sep < 0) return;
    const length = Number(/Content-Length:\s*(\d+)/i.exec(buffer.subarray(0, sep).toString())[1]);
    if (buffer.length < sep + 4 + length) return;
    const msg = JSON.parse(buffer.subarray(sep + 4, sep + 4 + length).toString());
    buffer = buffer.subarray(sep + 4 + length);
    if (msg.method === 'reportMutationTestProgress') {
      progress.push({ t: Date.now(), params: msg.params });
    } else if (pending.has(msg.id)) {
      pending.get(msg.id)(msg);
      pending.delete(msg.id);
    }
  }
});
function call(method, params) {
  const id = nextId++;
  const body = Buffer.from(JSON.stringify({ jsonrpc: '2.0', id, method, params }));
  child.stdin.write(`Content-Length: ${body.length}\r\n\r\n`);
  child.stdin.write(body);
  return new Promise((resolve) => pending.set(id, resolve));
}

const t0 = Date.now();
const configured = await call('configure', { configFilePath: 'stryker.config.json' });
const discovered = await call('discover', {});
const tDiscover = Date.now();
const tested = await call('mutationTest', {});
const tDone = Date.now();
const scoped = await call('discover', { files: [{ path: 'src/untested.js' }] });
child.kill();

const reference = JSON.parse(fs.readFileSync(reportPath, 'utf8'));
const key = (file, m) => `${file}:${m.location.start.line}:${m.location.start.column}:${m.mutatorName}:${m.replacement ?? ''}`;
const refStatus = new Map();
for (const [file, f] of Object.entries(reference.files)) for (const m of f.mutants) refStatus.set(key(file, m), m.status);
const mspStatus = new Map();
for (const p of progress) for (const [file, f] of Object.entries(p.params.files)) for (const m of f.mutants) mspStatus.set(key(file, m), m.status);
const discoveredCount = Object.values(discovered.result?.files ?? {}).reduce((n, f) => n + f.mutants.length, 0);
const mismatches = [...refStatus].filter(([k, s]) => mspStatus.get(k) !== s).map(([k, s]) => `${k}: report ${s}, msp ${mspStatus.get(k)}`);

console.log(JSON.stringify({
  configure: configured.result ?? configured.error,
  discoverMs: tDiscover - t0,
  discovered: discoveredCount,
  scopedDiscover: Object.keys(scoped.result?.files ?? {}),
  mutationTestMs: tDone - tDiscover,
  mutationTestResult: tested.result ?? tested.error,
  progressNotifications: progress.length,
  mspMutants: mspStatus.size,
  referenceMutants: refStatus.size,
  firstNotificationAfterMs: progress.length ? progress[0].t - tDiscover : null,
  sampleNotification: progress[0]?.params,
  mismatches,
}, null, 1));
