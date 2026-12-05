// A StrykerJS Reporter plugin writing controller events as NDJSON. It only imports sibling files and Node, because
// it is loaded by absolute path from outside node_modules and cannot resolve @stryker-mutator/api.
// It emits planReady and mutantTested, never mutantStarted (StrykerJS has no per-mutant start hook). The run's
// runFinished is written by run.mjs after the report is normalised.
import { appendFileSync, readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { applyIgnores, readIgnoreRules } from './ignores.mjs';
import { toWorkspacePath } from './paths.mjs';
import { toMutantResult } from './statuses.mjs';

export const REPORTER_NAME = 'controller-events';
export const EVENTS_ENV = 'MUTATION_ADAPTER_EVENTS_FILE';
export const WORKSPACE_ENV = 'MUTATION_ADAPTER_WORKSPACE';

export const AUDIT_ENV = 'MUTATION_ADAPTER_AUDIT';
export const NARROWED_ENV = 'MUTATION_ADAPTER_NARROWED';
export const EXCLUDED_ENV = 'MUTATION_ADAPTER_EXCLUDED';

export function appendEvent(eventsFile, event) {
  appendFileSync(eventsFile, `${JSON.stringify(event)}\n`);
}

/**
 * `rules` are the parsed ignore rules and `excluded` the mutators the controller's selection removed: the live
 * results get the same relabelling and filtering as the final report.
 */
export function createReporter({ eventsFile, workspace, rules = [], audit = false, narrowed = false, excluded = [] }) {
  const drop = new Set(excluded);
  const sources = new Map();
  const sourceOf = (fileName) => {
    if (!sources.has(fileName)) {
      try { sources.set(fileName, readFileSync(resolve(workspace, fileName), 'utf8')); } catch { sources.set(fileName, ''); }
    }
    return sources.get(fileName);
  };
  const entry = (m, status) => {
    const file = toWorkspacePath(workspace, m.fileName);
    const mutant = toMutantResult(m, status);
    if (rules.length > 0 && status === undefined) {
      applyIgnores({ report: { files: { [file]: { source: sourceOf(m.fileName), mutants: [mutant] } } }, rules, audit, narrowed });
    }
    return { file, mutant };
  };
  return {
    onMutationTestingPlanReady({ mutantPlans }) {
      // Planned mutants carry 0-based positions; results and the report are 1-based.
      const oneBased = ({ line, column }) => ({ line: line + 1, column: column + 1 });
      const planned = (m) => ({ ...m, location: { start: oneBased(m.location.start), end: oneBased(m.location.end) } });
      appendEvent(eventsFile, { type: 'planReady', mutants: mutantPlans.filter((p) => !drop.has(p.mutant.mutatorName)).map((p) => entry(planned(p.mutant), 'Pending')) });
    },
    onMutantTested(result) {
      if (drop.has(result.mutatorName)) return;
      appendEvent(eventsFile, { type: 'mutantTested', ...entry(result) });
    },
  };
}

class EventsReporter {
  constructor() {
    const eventsFile = process.env[EVENTS_ENV];
    const workspace = process.env[WORKSPACE_ENV];
    if (!eventsFile || !workspace) {
      process.stderr.write(`strykerjs: ${EVENTS_ENV} or ${WORKSPACE_ENV} is not set; live events are off
`);
      return;
    }
    let excluded = [];
    try { excluded = JSON.parse(process.env[EXCLUDED_ENV] ?? '[]'); } catch { /* no filter */ }
    Object.assign(this, createReporter({
      eventsFile,
      workspace,
      rules: readIgnoreRules(workspace).rules,
      audit: process.env[AUDIT_ENV] === '1',
      narrowed: process.env[NARROWED_ENV] === '1',
      excluded,
    }));
  }
}
EventsReporter.prototype.onMutationTestingPlanReady = function noop() {};
EventsReporter.prototype.onMutantTested = function noop() {};
EventsReporter.inject = [];

export const strykerPlugins = [{ kind: 'Reporter', name: REPORTER_NAME, injectableClass: EventsReporter }];
