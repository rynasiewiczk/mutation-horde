package pl.rynasiewicz.mutationtesting.cli

import pl.rynasiewicz.mutationtesting.history.Change
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.report.Metrics
import java.util.Locale

/** The ratchet verdict: [decision], the mutant keys it lists, and warnings that do not change the verdict. */
data class RatchetOutcome(val decision: GateDecision, val newlySurvived: List<String>, val warnings: List<String>)

/** The CI ratchet: a run fails when a mutant survives that a baseline run detected, or the score drops too far. Pure. */
object RatchetDecision {
    const val REGRESSION = 5
    const val NO_BASELINE = 6

    /** The `--ratchet` value that selects the newest full run of the target. */
    const val LATEST_FULL = "latest-full"

    /** The baseline [spec] names among [entries] (newest first): a run id, or [LATEST_FULL] for the newest full run of [target]. Null when none. */
    fun resolveBaseline(spec: String, target: String, entries: List<HistoryEntry>): HistoryEntry? =
        if (spec == LATEST_FULL) entries.firstOrNull { it.target == target && !it.partial && !it.audit }
        else entries.firstOrNull { it.runId == spec }

    /**
     * Compares [current] with [baseline] over the mutants both hold. Any newly survived mutant fails (5); so does a
     * score drop over [maxDrop] points, the score taken over the shared mutants only. No baseline, or one whose keys
     * cannot be joined to this run's, is 6.
     */
    fun decide(baseline: HistoryEntry?, current: HistoryEntry, maxDrop: Double?): RatchetOutcome {
        if (baseline == null) return RatchetOutcome(GateDecision(NO_BASELINE, "no baseline to compare against"), emptyList(), emptyList())
        if (baseline.audit || current.audit || !baseline.comparable || !current.comparable) {
            val why = "no baseline to compare against: run ${baseline.runId} cannot be compared with this run"
            return RatchetOutcome(GateDecision(NO_BASELINE, why), emptyList(), emptyList())
        }
        val warnings = if (baseline.fingerprint != current.fingerprint) {
            listOf("baseline ${baseline.runId} was run with a different fingerprint; comparing anyway")
        } else emptyList()
        val survived = HistoryStore.changes(baseline, current).filterValues { it == Change.NEWLY_SURVIVED }.keys.sorted()
        val shared = current.statuses.keys.filter { it in baseline.statuses }
        val before = Metrics.of(shared.map { baseline.statuses.getValue(it) }).mutationScore
        val after = Metrics.of(shared.map { current.statuses.getValue(it) }).mutationScore
        val drop = if (before != null && after != null) before - after else null
        val reasons = mutableListOf<String>()
        if (survived.isNotEmpty()) reasons += "${survived.size} newly survived against ${baseline.runId}"
        if (maxDrop != null && drop != null && drop > maxDrop) {
            reasons += "score dropped ${points(drop)} points > max ${points(maxDrop)} against ${baseline.runId}"
        }
        if (reasons.isNotEmpty()) return RatchetOutcome(GateDecision(REGRESSION, reasons.joinToString("; ")), survived, warnings)
        val shown = drop?.let { "score change ${points(-it)} points" } ?: "no score to compare"
        return RatchetOutcome(GateDecision(GateDecision.PASS, "ratchet: none newly survived, $shown against ${baseline.runId}"), emptyList(), warnings)
    }

    private fun points(value: Double) = String.format(Locale.ROOT, "%.2f", value)
}
