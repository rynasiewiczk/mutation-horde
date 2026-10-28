// Spike check: a report against the current mutation-testing-report-schema.
// Uses the PIT spike's node_modules (run `npm install` in ../pit first).
//   node validate.mjs <report.json>
import fs from 'node:fs';
import path from 'node:path';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const require = createRequire(path.join(here, '../pit/package.json'));
const Ajv = require('ajv');
// The package's `exports` hides the JSON files from require.resolve.
const pkg = path.join(here, '../pit/node_modules/mutation-testing-report-schema');
const schemaPath = path.join(pkg, 'dist/src/mutation-testing-report-schema.json');
const version = JSON.parse(fs.readFileSync(path.join(pkg, 'package.json'), 'utf8')).version;

const report = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
const ajv = new Ajv({ strict: false, allErrors: true, logger: false });
const valid = ajv.validate(JSON.parse(fs.readFileSync(schemaPath, 'utf8')), report);
const keys = Object.keys(report.files);
console.log(JSON.stringify({
  schemaPackage: version,
  schemaVersion: report.schemaVersion,
  valid,
  errors: (ajv.errors ?? []).slice(0, 8).map((e) => `${e.instancePath} ${e.message}`),
  projectRoot: report.projectRoot,
  backslashKeys: keys.filter((k) => k.includes('\\')).length,
  absoluteKeys: keys.filter((k) => /^([A-Za-z]:|\/)/.test(k)).length,
}, null, 1));
process.exitCode = valid ? 0 : 1;
