import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { AdapterError, describe } from './describe.mjs';

const USAGE = 'usage: cli.mjs describe --workspace DIR';

function option(args, name) {
  const i = args.indexOf(name);
  return i >= 0 ? args[i + 1] : undefined;
}

export function main(argv, out = process.stdout, err = process.stderr) {
  const [command, ...rest] = argv;
  try {
    switch (command) {
      case 'describe': {
        const description = describe(resolve(option(rest, '--workspace') ?? '.'));
        for (const w of description.warnings) err.write(`warning: ${w}\n`);
        out.write(`${JSON.stringify(description)}\n`);
        return 0;
      }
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
  process.exitCode = main(process.argv.slice(2));
}
