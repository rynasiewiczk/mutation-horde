// A StrykerJS Reporter plugin writing controller events as NDJSON. It only imports sibling files and Node, because
// it is loaded by absolute path from outside node_modules and cannot resolve @stryker-mutator/api.
// It emits planReady and mutantTested, never mutantStarted (StrykerJS has no per-mutant start hook). The run's
// runFinished is written by run.mjs after the report is normalised.
import { appendFileSync } from 'node:fs';
import { toWorkspacePath } from './paths.mjs';
import { toMutantResult } from './statuses.mjs';

export const REPORTER_NAME = 'controller-events';
export const EVENTS_ENV = 'MUTATION_ADAPTER_EVENTS_FILE';
export const WORKSPACE_ENV = 'MUTATION_ADAPTER_WORKSPACE';

export function appendEvent(eventsFile, event) {
  appendFileSync(eventsFile, `${JSON.stringify(event)}\n`);
}

export function createReporter({ eventsFile, workspace }) {
  const entry = (m, status) => ({ file: toWorkspacePath(workspace, m.fileName), mutant: toMutantResult(m, status) });
  return {
    onMutationTestingPlanReady({ mutantPlans }) {
      // Planned mutants carry 0-based positions; results and the report are 1-based.
      const oneBased = ({ line, column }) => ({ line: line + 1, column: column + 1 });
      const planned = (m) => ({ ...m, location: { start: oneBased(m.location.start), end: oneBased(m.location.end) } });
      appendEvent(eventsFile, { type: 'planReady', mutants: mutantPlans.map((p) => entry(planned(p.mutant), 'Pending')) });
    },
    onMutantTested(result) {
      appendEvent(eventsFile, { type: 'mutantTested', ...entry(result) });
    },
  };
}

class EventsReporter {
  constructor() {
    Object.assign(this, createReporter({ eventsFile: process.env[EVENTS_ENV], workspace: process.env[WORKSPACE_ENV] }));
  }
}
EventsReporter.inject = [];

export const strykerPlugins = [{ kind: 'Reporter', name: REPORTER_NAME, injectableClass: EventsReporter }];
