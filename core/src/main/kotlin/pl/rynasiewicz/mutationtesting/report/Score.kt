package pl.rynasiewicz.mutationtesting.report

import pl.rynasiewicz.mutationtesting.config.BuiltInDefaults
import pl.rynasiewicz.mutationtesting.config.Display
import pl.rynasiewicz.mutationtesting.config.ReportStatus
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.controller.MutantStatus

/**
 * Counts and scores as `mutation-testing-metrics` defines them: Killed and Timeout are detected,
 * Survived and NoCoverage undetected, CompileError and RuntimeError invalid, Ignored left out.
 * A score is null when its denominator is empty: no score, never 0 or 100.
 */
data class Metrics(val counts: Map<MutantStatus, Int>) {
    fun count(status: MutantStatus) = counts[status] ?: 0

    val detected get() = count(MutantStatus.Killed) + count(MutantStatus.Timeout)
    val undetected get() = count(MutantStatus.Survived) + count(MutantStatus.NoCoverage)
    val covered get() = detected + count(MutantStatus.Survived)
    val valid get() = detected + undetected
    val invalid get() = count(MutantStatus.CompileError) + count(MutantStatus.RuntimeError)

    val mutationScore: Double? get() = percent(detected, valid)
    val coveredCodeScore: Double? get() = percent(detected, covered)

    /** The covered-code score is shown next to the score only where it can differ, when there is NoCoverage. */
    val showsCoveredCodeScore get() = count(MutantStatus.NoCoverage) > 0 && coveredCodeScore != null

    // Divided first, as mutation-testing-metrics does, so the floating-point result is identical.
    private fun percent(part: Int, whole: Int): Double? = if (whole == 0) null else part.toDouble() / whole * PERCENT

    companion object {
        private const val PERCENT = 100.0

        fun of(statuses: Iterable<MutantStatus>): Metrics = Metrics(statuses.groupingBy { it }.eachCount())
    }
}

enum class ScoreLevel { HIGH, WARNING, LOW }

/** Stryker's thresholds: at or above `high` is high, at or above `low` is a warning, below `low` is low. */
fun Thresholds.level(score: Double?): ScoreLevel? = when {
    score == null -> null
    score >= high!! -> ScoreLevel.HIGH
    score >= low!! -> ScoreLevel.WARNING
    else -> ScoreLevel.LOW
}

/**
 * How each status shows in the test tree. Presentation only: it never touches a score. Keys the
 * configured map leaves out fall back to the built-in defaults one by one.
 */
class StatusMapping(configured: Map<ReportStatus, Display>?) {
    private val map = BuiltInDefaults.workspace.results!!.statusMap!! + configured.orEmpty()

    fun display(status: ReportStatus): Display = map.getValue(status)
}
