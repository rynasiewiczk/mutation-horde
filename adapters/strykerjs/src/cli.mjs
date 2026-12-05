import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { AdapterError, describe } from './describe.mjs';
import { cleanup } from './cleanup.mjs';
import { run } from './run.mjs';
import { listTargets } from './targets.mjs';
import { listImports } from './imports.mjs';

const USAGE = 'usage: cli.mjs describe --workspace DIR | listTargets --workspace DIR | listImports --workspace DIR | cleanup --workspace DIR | run --workspace DIR --report-path FILE --events-file FILE [--timeout S] [--jobs N] [--target LIST] [--tests LIST]';

function option(args, name) {
  const i = args.indexOf(name);
  return i >= 0 ? args[i + 1] : undefined;
}

export async function main(argv, out = process.stdout, err = process.stderr) {
  const [command, ...rest] = argv;
  try {
    switch (command) {
      case 'describe': {
        const { warnings, ...description } = describe(resolve(option(rest, '--workspace') ?? '.'));
        for (const w of warnings) err.write(`warning: ${w}\n`);
        out.write(`${JSON.stringify(description)}\n`);
        return 0;
      }
      case 'run': {
        const workspace = resolve(option(rest, '--workspace') ?? '.');
        const params = {
          reportPath: option(rest, '--report-path'),
          eventsFile: option(rest, '--events-file'),
          timeout: option(rest, '--timeout') || undefined,
          jobs: option(rest, '--jobs') || undefined,
          target: option(rest, '--target') || undefined,
          tests: option(rest, '--tests') || undefined,
        };
        if (!params.reportPath || !params.eventsFile) {
          err.write(`--report-path and --events-file are required
${USAGE}
`);
          return 64;
        }
        return await run({ workspace, params });
      }
      case 'listTargets':
        out.write(`${JSON.stringify(listTargets(resolve(option(rest, '--workspace') ?? '.')))}
`);
        return 0;
      case 'listImports':
        out.write(`${JSON.stringify(listImports(resolve(option(rest, '--workspace') ?? '.')))}
`);
        return 0;
      case 'cleanup':
        cleanup(resolve(option(rest, '--workspace') ?? '.'));
        return 0;
      default:
        err.write(`${command === undefined ? 'no command given' : `unknown command '${command}'`}\n${USAGE}\n`);
        return 64;
    }
  } catch (e) {
    if (!(e instanceof AdapterError)) throw e;
    err.write(`${e.message}\n`);
    return 1;
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  process.exitCode = await main(process.argv.slice(2));
}
