import { readdirSync } from 'node:fs';
import { join } from 'node:path';

const SKIP_DIRS = new Set(['node_modules', '.stryker-tmp', '.mutation', 'dist', '.git']);
const SOURCE = /\.(?:[cm]?[jt]s|[jt]sx)$/;
const DECLARATION = /\.d\.[cm]?ts$/;
const TEST = /\.(?:test|spec)\.(?:[cm]?[jt]s|[jt]sx)$/;

function stem(file) {
  const base = file.slice(file.lastIndexOf('/') + 1);
  return base.replace(/\.(?:test|spec)(?=\.[^.]+$)/, '').replace(/\.[^.]+$/, '');
}

function nestedRoots(env) {
  return new Set(
    (env.MUTATION_NESTED_ROOTS ?? '')
      .split('\n')
      .map((r) => r.trim().replace(/\/+$/, ''))
      .filter(Boolean),
  );
}

function walk(workspace, rel, skipped, files) {
  for (const entry of readdirSync(join(workspace, rel), { withFileTypes: true })) {
    const path = rel ? `${rel}/${entry.name}` : entry.name;
    if (entry.isDirectory()) {
      if (!SKIP_DIRS.has(entry.name) && !skipped.has(path)) walk(workspace, path, skipped, files);
    } else if (entry.isFile() && SOURCE.test(entry.name) && !DECLARATION.test(entry.name)) {
      files.add(path);
    }
  }
}

export function listTargets(workspace, env = process.env) {
  const files = new Set();
  walk(workspace, '', nestedRoots(env), files);
  const sorted = [...files].sort();
  const tests = sorted.filter((f) => TEST.test(f));
  return sorted
    .filter((f) => !TEST.test(f))
    .map((target) => ({ target, tests: tests.filter((t) => stem(t) === stem(target)) }));
}
