package pl.rynasiewicz.mutationtesting.cli

import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.history.Change
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.MutantKeys
import pl.rynasiewicz.mutationtesting.report.Metrics
import java.util.Locale

/** The ratchet verdict: [decision], the mutant keys it lists, and warnings that do not change the verdict. */
data class RatchetOutcome(val decision: GateDecision, val newlySurvived: List<String>, val warnings: List<String>, val summary: String? = null, val newSurvivors: List<String> = emptyList())

/** What a confirm re-run settled: the newly survived keys that survived again ([regressions]) and what to warn about. */
data class Confirmation(val regressions: List<String>, val warnings: List<String> = emptyList())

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
     * Compares [current] with [baseline] over the stable mutant keys both hold. Any newly survived mutant fails (5); so
     * does a drop of the whole-run score over [maxDrop] points, and more than [maxNewSurvivors] stable mutants that
     * survive in [current] without being in the baseline. No baseline, a narrowed current run, a baseline that is
     * narrowed or partial, for another target, empty, or whose shared keys are fewer than [minOverlap] (a fraction of this run's
     * mutants, Ignored ones excluded on both sides, and never zero) cannot be compared: 6. A [maxDrop] over a
     * sampled or subset run on either side is 6 too: the scores cover different mutants.
     * With [confirm], the newly survived keys are first re-run through it; only the [Confirmation.regressions] fail,
     * and each of the others is warned about as not reproduced.
     */
    fun decide(
        baseline: HistoryEntry?,
        current: HistoryEntry,
        maxDrop: Double?,
        minOverlap: Double? = null,
        maxNewSurvivors: Int? = null,
        confirm: ((List<String>) -> Confirmation)? = null,
    ): RatchetOutcome {
        if (baseline == null) return refuse("no baseline to compare against")
        if (baseline.audit || current.audit || !baseline.comparable || !current.comparable) {
            return refuse("no baseline to compare against: run ${baseline.runId} cannot be compared with this run")
        }
        if (baseline.narrowedRun) return refuse("baseline ${baseline.runId} is not comparable: it ran a narrowed test selection")
        if (current.narrowedRun) return refuse("this run is not comparable: it ran a narrowed test selection, whose survivors the full suite may kill")
        if (baseline.partialRun) return refuse("baseline ${baseline.runId} is not comparable: it was a partial run")
        if (baseline.target != current.target) {
            return refuse("baseline ${baseline.runId} is not comparable: it is for target ${baseline.target}, this run for ${current.target}")
        }
        if (baseline.statuses.isEmpty()) return refuse("baseline ${baseline.runId} is not comparable: it holds no mutants")
        if (maxDrop != null) {
            val unlike = if (current.sampled || current.subset) "this run is " + (if (current.sampled) "sampled" else "a subset rerun")
            else if (baseline.sampled || baseline.subset) "baseline ${baseline.runId} is " + (if (baseline.sampled) "sampled" else "a subset rerun") else null
            if (unlike != null) return refuse("max-drop cannot compare scores: $unlike, so the two scores cover different mutants")
        }
        val counted = current.statuses.filterValues { it != MutantStatus.Ignored }.keys
        val shared = counted.filter { MutantKeys.isStable(it) && baseline.statuses[it].let { status -> status != null && status != MutantStatus.Ignored } }
        val total = counted.size
        val summary = "compared ${shared.size} of $total mutants (${total - shared.size} not comparable)"
        val overlap = if (total == 0) 0.0 else shared.size.toDouble() / total
        if (shared.isEmpty() || (minOverlap != null && overlap < minOverlap)) {
            val need = minOverlap?.let { ", below the minimum ${points(it * 100)}%" }.orEmpty()
            val why = "baseline ${baseline.runId} is not comparable: $summary, overlap ${points(overlap * 100)}%$need"
            return RatchetOutcome(GateDecision(NO_BASELINE, why), emptyList(), emptyList(), summary)
        }
        val warnings = mutableListOf<String>()
        if (baseline.fingerprint != current.fingerprint) {
            warnings += "baseline ${baseline.runId} was run with a different fingerprint; comparing anyway"
        }
        val changed = HistoryStore.changes(baseline, current).filterValues { it == Change.NEWLY_SURVIVED }.keys.sorted()
        val survived = if (confirm == null || changed.isEmpty()) changed else {
            val confirmation = confirm(changed)
            val kept = confirmation.regressions.toSet()
            warnings += confirmation.warnings
            changed.filter { it !in kept }.forEach { warnings += "newly survived mutant $it did not reproduce on the re-run" }
            changed.filter { it in kept }
        }
        val newSurvivors = current.statuses.filter { (key, status) -> MutantKeys.isStable(key) && key !in baseline.statuses && status == MutantStatus.Survived }.keys.sorted()
        val before = Metrics.of(baseline.statuses.values).mutationScore
        val after = Metrics.of(current.statuses.values).mutationScore
        val drop = if (before != null && after != null) before - after else null
        val reasons = mutableListOf<String>()
        if (survived.isNotEmpty()) reasons += "${survived.size} newly survived against ${baseline.runId}"
        if (maxDrop != null && drop != null && drop > maxDrop) {
            reasons += "score dropped ${points(drop)} points > max ${points(maxDrop)} against ${baseline.runId}"
        }
        if (maxNewSurvivors != null && newSurvivors.size > maxNewSurvivors) {
            reasons += "${newSurvivors.size} new mutants survived (not in baseline) > max $maxNewSurvivors"
        }
        if (reasons.isNotEmpty()) return RatchetOutcome(GateDecision(REGRESSION, reasons.joinToString("; ")), survived, warnings, summary, newSurvivors)
        val shown = drop?.let { "score change ${points(-it)} points" } ?: "no score to compare"
        return RatchetOutcome(GateDecision(GateDecision.PASS, "ratchet: none newly survived, $shown against ${baseline.runId}"), emptyList(), warnings, summary, newSurvivors)
    }

    private fun refuse(why: String) = RatchetOutcome(GateDecision(NO_BASELINE, why), emptyList(), emptyList())

    private fun points(value: Double) = String.format(Locale.ROOT, "%.2f", value)
}

/**
 * How many newly survived mutants a ratchet re-runs before it stops: each re-run can be a whole build on an adapter
 * that tests out of process. The keys past the cap are not re-run and stay regressions, with one warning.
 */
object ConfirmCap {
    const val MAX = 25

    /** The first [max] of [keys] to re-run, and the rest. */
    fun split(keys: List<String>, max: Int = MAX): Pair<List<String>, List<String>> = keys.take(max) to keys.drop(max)

    fun warning(skipped: Int, max: Int = MAX) = "$skipped newly survived mutants were not re-run: only the first $max are re-run"
}
