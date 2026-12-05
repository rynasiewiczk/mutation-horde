// Spike: a StrykerJS reporter plugin that writes controller events as NDJSON.
// Import-free on purpose: loaded from an absolute path outside node_modules, so
// it cannot resolve @stryker-mutator/api; the plugin declaration is a plain object.
// Events: planReady, mutantTested, runFinished. Never mutantStarted (no per-mutant start hook).
import fs from 'node:fs';
import path from 'node:path';

const eventsFile = process.env.MUTATION_EVENTS_FILE ?? 'events.ndjson';
const root = process.cwd();
const rel = (f) => path.relative(root, path.resolve(root, f)).split(path.sep).join('/');

class EventsReporter {
  constructor() {
    fs.writeFileSync(eventsFile, '');
  }
  #emit(event) {
    fs.appendFileSync(eventsFile, JSON.stringify({ ...event, t: Date.now() }) + '\n');
  }
  onMutationTestingPlanReady({ mutantPlans }) {
    this.#emit({ type: 'planReady', mutants: mutantPlans.length,
      earlyResults: mutantPlans.filter((p) => p.plan === 'EarlyResult').length });
  }
  onMutantTested(r) {
    this.#emit({ type: 'mutantTested', id: r.id, file: rel(r.fileName), location: r.location,
      mutator: r.mutatorName, status: r.status });
  }
  onMutationTestReportReady() {
    this.#emit({ type: 'runFinished', report: 'reports/mutation/mutation.json' });
  }
}
EventsReporter.inject = [];

export const strykerPlugins = [{ kind: 'Reporter', name: 'controller-events', injectableClass: EventsReporter }];
