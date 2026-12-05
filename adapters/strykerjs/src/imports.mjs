import { readFileSync, existsSync, statSync } from 'node:fs';
import { join, posix } from 'node:path';
import { listTargets } from './targets.mjs';

const EXTENSIONS = ['.ts', '.tsx', '.js', '.jsx', '.mjs', '.cjs', '.mts', '.cts'];
const JS_TO_TS = { '.js': ['.ts', '.tsx'], '.jsx': ['.tsx'], '.mjs': ['.mts'], '.cjs': ['.cts'] };
const SPECIFIER = [
  /\b(?:import|export)\s+(?:type\s+)?(?:[\w*${}\s,]*?\s+from\s+)?(['"])([^'"\n]+)\1/g,
  /\bimport\s*\(\s*(['"])([^'"\n]+)\1\s*\)/g,
  /\brequire\s*\(\s*(['"])([^'"\n]+)\1\s*\)/g,
];

function stripComments(text) {
  return text.replace(/\/\*[\s\S]*?\*\/|(^|[^:'"\\])\/\/[^\n]*/g, '$1');
}

function specifiers(text) {
  const found = new Set();
  const code = stripComments(text);
  for (const re of SPECIFIER) for (const m of code.matchAll(re)) found.add(m[2]);
  return [...found];
}

function isFile(workspace, rel) {
  const full = join(workspace, rel);
  return existsSync(full) && statSync(full).isFile();
}

function resolveBase(workspace, base) {
  const candidates = [base];
  const ext = posix.extname(base);
  for (const alt of JS_TO_TS[ext] ?? []) candidates.push(base.slice(0, -ext.length) + alt);
  for (const e of EXTENSIONS) candidates.push(base + e);
  for (const e of EXTENSIONS) candidates.push(`${base}/index${e}`);
  return candidates.find((c) => isFile(workspace, c));
}

function readTsconfig(workspace) {
  const path = join(workspace, 'tsconfig.json');
  if (!existsSync(path)) return { baseUrl: '.', paths: {} };
  try {
    const text = stripComments(readFileSync(path, 'utf8')).replace(/,(\s*[}\]])/g, '$1');
    const options = JSON.parse(text).compilerOptions ?? {};
    const baseUrl = options.baseUrl ?? (options.paths ? '.' : '.');
    return { baseUrl: posix.normalize(baseUrl), paths: options.paths ?? {} };
  } catch {
    return { baseUrl: '.', paths: {} };
  }
}

function aliasTargets(spec, paths) {
  const out = [];
  for (const [pattern, replacements] of Object.entries(paths)) {
    const star = pattern.indexOf('*');
    if (star < 0) {
      if (pattern === spec) out.push(...replacements);
    } else {
      const head = pattern.slice(0, star);
      const tail = pattern.slice(star + 1);
      if (spec.startsWith(head) && spec.endsWith(tail) && spec.length >= head.length + tail.length) {
        const mid = spec.slice(head.length, spec.length - tail.length);
        out.push(...replacements.map((r) => r.replace('*', mid)));
      }
    }
  }
  return out;
}

function resolveSpecifier(workspace, from, spec, tsconfig) {
  if (spec.startsWith('.')) {
    const base = posix.normalize(posix.join(posix.dirname(from), spec));
    return resolveBase(workspace, base) ?? `.mutation/unresolved/${spec}`;
  }
  const aliases = aliasTargets(spec, tsconfig.paths);
  if (aliases.length === 0) return null;
  for (const a of aliases) {
    const hit = resolveBase(workspace, posix.normalize(posix.join(tsconfig.baseUrl, a)));
    if (hit) return hit;
  }
  return `.mutation/unresolved/${spec}`;
}

export function listImports(workspace, env = process.env) {
  const files = new Set();
  for (const t of listTargets(workspace, env)) {
    files.add(t.target);
    for (const x of t.tests) files.add(x);
  }
  const tsconfig = readTsconfig(workspace);
  const result = {};
  for (const file of [...files].sort()) {
    const edges = new Set();
    for (const spec of specifiers(readFileSync(join(workspace, file), 'utf8'))) {
      const r = resolveSpecifier(workspace, file, spec, tsconfig);
      if (r !== null && r !== file) edges.add(r);
    }
    result[file] = [...edges].sort();
  }
  return result;
}
