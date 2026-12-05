import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';

export const IGNORE_FILE = 'mutation-ignore.json';

const fail = (why) => ({ rules: [], warnings: [`strykerjs: ${IGNORE_FILE} ${why}; no ignore rule was applied`], malformed: true });

function globRegExp(glob, { path }) {
  let out = '';
  for (let i = 0; i < glob.length; i++) {
    const c = glob[i];
    if (c === '*' && glob[i + 1] === '*') {
      i += 1;
      if (glob[i + 1] === '/') { i += 1; out += '(?:.*/)?'; } else out += '.*';
    } else if (c === '*') out += path ? '[^/]*' : '[^.]*';
    else if (c === '?') out += path ? '[^/]' : '.';
    else out += c.replace(/[.+^${}()|[\]\\]/g, '\\$&');
  }
  return new RegExp(`^${out}$`, path ? '' : 'i');
}

/** Rules of `mutation-ignore.json`; a bad rule is dropped with a warning, a bad file fails closed. */
export function parseIgnoreRules(text) {
  let root;
  try { root = JSON.parse(text); } catch (e) { return fail(`is not valid JSON: ${e.message}`); }
  if (!root || !Array.isArray(root.rules)) return fail('must be {"rules": [...]}');
  const rules = [];
  const warnings = [];
  root.rules.forEach((entry, index) => {
    const bad = (why) => warnings.push(`strykerjs: ${IGNORE_FILE}#${index}: ${why}; the rule is ignored`);
    if (!entry || typeof entry !== 'object' || Array.isArray(entry)) return bad('a rule must be an object');
    if ((entry.path === undefined) === (entry.call === undefined)) return bad('a rule needs exactly one of path and call');
    const target = entry.path ?? entry.call;
    if (typeof target !== 'string') return bad('path and call must be strings');
    const mutators = entry.mutators ?? [];
    if (!Array.isArray(mutators) || mutators.some((m) => typeof m !== 'string')) return bad('mutators must be a list of strings');
    const call = entry.call === undefined ? undefined : target.trim();
    if (call !== undefined && (!call || call.startsWith('.') || call.endsWith('.'))) return bad('a call rule needs a method name, as <method> or <target>.<method>');
    if (typeof entry.reason !== 'string' || !entry.reason.trim()) return bad('a rule needs a non-empty reason');
    const filter = mutators.filter((m) => m.trim());
    const source = `${IGNORE_FILE}#${index}`;
    const reason = entry.reason.trim();
    const sorted = [...filter].sort();
    rules.push({
      index,
      path: entry.path,
      call,
      mutators: filter,
      hasMutatorFilter: filter.length > 0,
      reason,
      source,
      statusReason: `${reason} (ignored by ${source})`,
      auditId: `${IGNORE_FILE}:${entry.path !== undefined ? `path=${entry.path}` : `call=${call}`}${filter.length ? ` mutators=${sorted.join(',')}` : ''}`,
      pathRe: entry.path === undefined ? undefined : globRegExp(entry.path, { path: true }),
      mutatorRes: filter.map((g) => globRegExp(g, { path: false })),
    });
  });
  return { rules, warnings, malformed: false };
}

export function readIgnoreRules(workspace) {
  const file = join(workspace, IGNORE_FILE);
  if (!existsSync(file)) return { rules: [], warnings: [], malformed: false };
  try { return parseIgnoreRules(readFileSync(file, 'utf8')); } catch (e) { return fail(`cannot be read: ${e.message}`); }
}

/** `!` patterns for `path` rules without a mutator filter, which Stryker never mutates. */
export function negatedPatterns(rules) {
  return [...new Set(rules.filter((r) => r.path !== undefined && !r.hasMutatorFilter).map((r) => `!${r.path}`))];
}

/** Source with strings, template text and comments blanked (newlines kept), so call scanning cannot see inside them. */
export function maskSource(src) {
  let out = '';
  let i = 0;
  const blank = (s) => s.replace(/[^\n]/g, ' ');
  while (i < src.length) {
    const two = src.slice(i, i + 2);
    if (two === '//') {
      const end = src.indexOf('\n', i);
      const stop = end < 0 ? src.length : end;
      out += blank(src.slice(i, stop)); i = stop;
    } else if (two === '/*') {
      const end = src.indexOf('*/', i + 2);
      const stop = end < 0 ? src.length : end + 2;
      out += blank(src.slice(i, stop)); i = stop;
    } else if (src[i] === '"' || src[i] === "'" || src[i] === '`') {
      const q = src[i];
      let j = i + 1;
      while (j < src.length && src[j] !== q && (q === '`' || src[j] !== '\n')) j += src[j] === '\\' ? 2 : 1;
      out += q + blank(src.slice(i + 1, j)) + (src[j] === q ? q : ''); i = j + 1;
    } else { out += src[i]; i += 1; }
  }
  return out.slice(0, src.length);
}

/** Every `a.b.method(...)` call: its dotted names and the offset range of the argument list. */
export function callSites(masked) {
  const sites = [];
  const re = /((?:[A-Za-z_$][\w$]*\s*(?:\?\.|\.)\s*)*)([A-Za-z_$][\w$]*)\s*\(/g;
  for (let m = re.exec(masked); m; m = re.exec(masked)) {
    const open = m.index + m[0].length - 1;
    let depth = 0;
    let end = masked.length;
    for (let i = open; i < masked.length; i++) {
      if (masked[i] === '(') depth += 1;
      else if (masked[i] === ')' && --depth === 0) { end = i + 1; break; }
    }
    const names = [...m[1].matchAll(/[A-Za-z_$][\w$]*/g)].map((x) => x[0]);
    sites.push({ names: [...names, m[2]], start: open, end });
  }
  return sites;
}

export function callMatches(rule, site) {
  const parts = rule.split('.');
  if (parts.length > site.names.length) return false;
  const tail = site.names.slice(site.names.length - parts.length);
  return parts.every((p, i) => globRegExp(p, { path: false }).test(tail[i]));
}

function offsetOf(source, { line, column }) {
  let offset = 0;
  for (let l = 1; l < line; l++) {
    const nl = source.indexOf('\n', offset);
    if (nl < 0) return null;
    offset = nl + 1;
  }
  return offset + column - 1;
}

/** The `// Stryker disable` comment that covers a mutant on `line`: `<line>` of its comment, or null. */
export function commentLine(source, line) {
  const lines = source.split(/\r?\n/);
  if (/\/\/\s*Stryker\s+disable\s+next-line\b/.test(lines[line - 2] ?? '')) return line - 1;
  let open = null;
  for (let i = 0; i < line && i < lines.length; i++) {
    if (/\/[/*]\s*Stryker\s+disable\b(?!\s+next-line)/.test(lines[i])) open = i + 1;
    else if (/\/[/*]\s*Stryker\s+restore\b/.test(lines[i])) open = null;
  }
  return open;
}

const auditVerdict = (status, narrowed) => ({
  Killed: 'noLongerNeeded',
  Survived: narrowed ? 'inconclusive' : 'stillNeeded',
  NoCoverage: 'uncovered',
  Timeout: 'inconclusive',
  CompileError: 'inconclusive',
  RuntimeError: 'inconclusive',
  Ignored: 'inconclusive',
})[status];

const auditReason = (source, status, narrowed) => ({
  Killed: `ignore ${source} no longer needed`,
  Timeout: `ignore ${source} (timed out, not proven)`,
  Survived: narrowed ? `ignore ${source} not proven needed (narrowed tests)` : `ignore ${source} still needed`,
  NoCoverage: `ignore ${source} not reached by the selected tests`,
})[status];

/** Core's statusReason for a mutant a `mutator.excludedMutations` entry removed. */
export const EXCLUDED_REASON = 'Ignored because of excluded mutation';

const TESTED = new Set(['Killed', 'Survived', 'NoCoverage', 'Timeout', 'CompileError', 'RuntimeError']);

/**
 * Applies the rules to a normalised report (workspace-relative keys), editing it in place. Outside an audit run a
 * mutant a rule covers is relabelled Ignored with its tested status; in one it keeps its status and gets
 * `auditVerdict`/`auditIgnore`. Mutants Stryker comments ignored are named `<path>:<line>`.
 * `targets` are the workspace's source files, to judge path rules stale. Returns `{warnings, unaudited}`.
 */
export function applyIgnores({ report, rules, audit = false, narrowed = false, targets = [] }) {
  const warnings = [];
  const matched = new Set();
  const relabelled = new Map();
  const callSeen = new Set();
  const scoped = new Set();
  let unaudited = 0;
  let auditIgnored = 0;

  for (const rule of rules) {
    if (rule.pathRe && [...targets, ...Object.keys(report.files)].some((t) => rule.pathRe.test(t))) scoped.add(rule.index);
  }
  for (const [path, file] of Object.entries(report.files)) {
    const source = file.source ?? '';
    let sites;
    const calls = () => (sites ??= callSites(maskSource(source)));
    for (const rule of rules.filter((r) => r.call !== undefined)) {
      if (calls().some((s) => callMatches(rule.call, s))) callSeen.add(rule.index);
    }
    for (const mutant of file.mutants) {
      const offset = rules.some((r) => r.call !== undefined) ? offsetOf(source, mutant.location.start) : null;
      const hits = rules.filter((r) => {
        if (r.hasMutatorFilter && !r.mutatorRes.some((re) => re.test(mutant.mutatorName))) return false;
        if (r.pathRe) return r.pathRe.test(path);
        return offset !== null && calls().some((s) => s.start <= offset && offset < s.end && callMatches(r.call, s));
      });
      for (const hit of hits) matched.add(hit.index);
      const status = mutant.status;
      const hit = hits[0];
      if (hit && audit) {
        const label = auditReason(hit.source, status, narrowed);
        if (label) mutant.statusReason = label;
        const verdict = auditVerdict(status, narrowed);
        if (verdict) { mutant.auditVerdict = verdict; mutant.auditIgnore = hit.auditId; }
        if (status === 'Ignored') auditIgnored += 1;
      } else if (hit && TESTED.has(status)) {
        mutant.status = 'Ignored';
        mutant.statusReason = `${hit.reason} (ignored by ${hit.source}; tested: ${status})`;
        if (hit.hasMutatorFilter || hit.call !== undefined) relabelled.set(hit.index, (relabelled.get(hit.index) ?? 0) + 1);
      } else if (hit && status === 'Ignored' && !mutant.statusReason?.includes(hit.source)) {
        mutant.statusReason = hit.statusReason;
      } else if (status === 'Ignored' && !mutant.statusReason?.startsWith(EXCLUDED_REASON)) {
        const line = commentLine(source, mutant.location.start.line);
        const where = `${path}:${line ?? mutant.location.start.line}`;
        mutant.statusReason = mutant.statusReason ? `${mutant.statusReason} (ignored by ${where})` : `ignored by ${where}`;
        if (audit) unaudited += 1;
      }
    }
  }

  for (const rule of rules.filter((r) => relabelled.has(r.index))) {
    warnings.push(`strykerjs: ${rule.source} cannot be applied before testing: its ${relabelled.get(rule.index)} mutant(s) were tested, then relabelled Ignored`);
  }
  if (auditIgnored > 0) warnings.push(`strykerjs: an audit run reported ${auditIgnored} mutant(s) an ignore covers as Ignored; their audit verdict is inconclusive`);
  for (const rule of rules) {
    if (rule.pathRe && !rule.hasMutatorFilter && !audit) {
      // Stryker never mutates a `!` file, so no mutant can match; the rule is stale only when no file does.
      if (targets.length > 0 && !targets.some((t) => rule.pathRe.test(t)) && !matched.has(rule.index)) {
        warnings.push(`strykerjs: stale ignore rule ${rule.source}: no file matches it`);
      }
      continue;
    }
    const judged = rule.call !== undefined ? callSeen.has(rule.index) : scoped.has(rule.index);
    if (!matched.has(rule.index) && judged) warnings.push(`strykerjs: stale ignore rule ${rule.source}: no mutant in the target matches it`);
  }
  return { warnings, unaudited };
}
