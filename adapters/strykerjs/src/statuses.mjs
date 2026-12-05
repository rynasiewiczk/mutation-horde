export const STATUSES = ['Killed', 'Survived', 'NoCoverage', 'Timeout', 'CompileError', 'RuntimeError', 'Ignored'];

/** A StrykerJS status as the report schema names it. Pending is never final: a leftover one is a runner failure. */
export function mapStatus(status) {
  return STATUSES.includes(status) ? status : 'RuntimeError';
}

/** The report-schema MutantResult for a StrykerJS mutant, with the optional fields only when present. */
export function toMutantResult(m, status = mapStatus(m.status)) {
  const out = { id: String(m.id), mutatorName: m.mutatorName, replacement: m.replacement, location: m.location, status };
  for (const key of ['statusReason', 'coveredBy', 'killedBy', 'testsCompleted', 'static']) {
    if (m[key] !== undefined) out[key] = m[key];
  }
  return out;
}
