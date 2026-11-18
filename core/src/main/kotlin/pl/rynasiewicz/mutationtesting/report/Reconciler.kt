package pl.rynasiewicz.mutationtesting.report

import com.fasterxml.jackson.databind.JsonNode
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.controller.AdapterEvent
import pl.rynasiewicz.mutationtesting.controller.FileMutant
import pl.rynasiewicz.mutationtesting.controller.MutantStatus

enum class MutantState {
    /** As the final report gives it. */
    REPORTED,

    /** Seen in events, missing from the final report; shown, never scored. */
    LOST,

    /** Planned or started in a run that ended without a report; not a result. */
    UNFINISHED,

    /** Tested in a run that ended without a report. */
    PARTIAL,
}

data class RunMutant(val mutant: FileMutant, val state: MutantState)

/** One run's mutants after the final report replaced the event-built picture. */
data class ReconciledRun(
    val mutants: List<RunMutant>,
    val partial: Boolean,
    val sampled: Boolean,
    val lost: Int,
    val added: Int,
    val changed: Int,
    /** The final report's `testFiles`, when it has them; what `killedBy` / `coveredBy` ids resolve against. */
    val testFiles: JsonNode? = null,
) {
    val mismatches get() = lost + added + changed

    /** Scores come only from a complete run's reported mutants. */
    val metrics: Metrics? get() = if (partial) null else Metrics.of(mutants.filter { it.state == MutantState.REPORTED }.map { it.mutant.mutant.status })

    /** The lines the output pane shows about the score; invalid and ignored mutants are always listed. */
    fun summary(thresholds: Thresholds, sampleSize: Int?): List<String> {
        val metrics = metrics ?: return listOf("Partial run: no score")
        val label = if (sampled) " (sampled, ${sampleSize ?: "?"} mutants)" else ""
        val score = metrics.mutationScore
        return buildList {
            add(
                if (score == null) "Mutation score: no score$label" else "Mutation score: ${format(score)}%$label, ${thresholds.level(score)!!.name.lowercase()}",
            )
            if (metrics.showsCoveredCodeScore) add("Score on covered code: ${format(metrics.coveredCodeScore!!)}%$label")
            add(
                "Invalid or ignored: ${metrics.count(MutantStatus.CompileError)} compile errors, " +
                    "${metrics.count(MutantStatus.RuntimeError)} runtime errors, ${metrics.count(MutantStatus.Ignored)} ignored",
            )
            if (mismatches > 0) add("Events and report disagree on $mismatches mutants: $lost lost, $added added, $changed changed")
        }
    }

    private fun format(score: Double) = "%.2f".format(java.util.Locale.ROOT, score)
}

/**
 * Builds a run's result. The final report is authoritative: it replaces the events by mutant id,
 * mutants seen only in events stay as [MutantState.LOST], report mutants with no event are added, and
 * a status disagreement goes the report's way. Without a report the run is partial.
 */
object Reconciler {
    fun reconcile(events: List<AdapterEvent>, report: MutationReport?, sampled: Boolean): ReconciledRun {
        val planned = events.filterIsInstance<AdapterEvent.PlanReady>().flatMap { it.mutants }
        val tested = events.filterIsInstance<AdapterEvent.MutantTested>().map { it.mutant }
        // A later event for the same id (a result after the plan) wins.
        val seen = (planned + tested).associateBy { it.mutant.id }
        if (report == null) {
            val testedIds = tested.map { it.mutant.id }.toSet()
            val mutants = seen.values.map {
                RunMutant(it, if (it.mutant.id in testedIds) MutantState.PARTIAL else MutantState.UNFINISHED)
            }
            return ReconciledRun(mutants, partial = true, sampled = sampled, lost = 0, added = 0, changed = 0)
        }
        val reported = report.mutants
        val reportedIds = reported.map { it.mutant.id }.toSet()
        val lost = seen.values.filter { it.mutant.id !in reportedIds }
        // An adapter without live events has nothing to disagree with.
        val added = if (seen.isEmpty()) 0 else reported.count { it.mutant.id !in seen }
        val testedById = tested.associateBy { it.mutant.id }
        val changed = reported.count { r -> testedById[r.mutant.id]?.let { it.mutant.status != r.mutant.status } == true }
        val mutants = reported.map { RunMutant(it, MutantState.REPORTED) } + lost.map { RunMutant(it, MutantState.LOST) }
        return ReconciledRun(mutants, partial = false, sampled = sampled, lost = lost.size, added = added, changed = changed, testFiles = report.testFiles)
    }
}
