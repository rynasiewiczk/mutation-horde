// Spike: a StrykerJS reporter plugin that writes controller events as NDJSON.
// The reporter API has no per-mutant start hook, so mutantStarted is emitted
// immediately before mutantFinished.
import fs from 'node:fs';
import { declareClassPlugin, PluginKind } from '@stryker-mutator/api/plugin';

const eventsFile = process.env.MUTATION_EVENTS_FILE ?? 'events.ndjson';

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
    const base = { id: r.id, file: r.fileName, location: r.location, mutator: r.mutatorName };
    this.#emit({ type: 'mutantStarted', ...base });
    this.#emit({ type: 'mutantFinished', ...base, status: r.status });
  }
  onMutationTestReportReady() {
    this.#emit({ type: 'runFinished', report: 'reports/mutation/mutation.json' });
  }
}
EventsReporter.inject = [];

export const strykerPlugins = [declareClassPlugin(PluginKind.Reporter, 'controller-events', EventsReporter)];
