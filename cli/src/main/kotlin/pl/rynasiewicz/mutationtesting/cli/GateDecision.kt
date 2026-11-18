package pl.rynasiewicz.mutationtesting.cli

import pl.rynasiewicz.mutationtesting.report.Metrics
import java.util.Locale

/** The CI verdict of a run: an exit code and a one-line reason. Pure. */
data class GateDecision(val exitCode: Int, val reason: String) {
    companion object {
        const val PASS = 0
        const val BELOW_BREAK = 2
        const val NO_SCORE = 3
        const val INCOMPLETE = 4

        /** An incomplete run never gates on its score; a null score never passes; a sampled run gates but says so. */
        fun decide(metrics: Metrics, breakAt: Int, coveredScore: Boolean, complete: Boolean, sampled: Boolean): GateDecision {
            if (!complete) return GateDecision(INCOMPLETE, "incomplete: the run did not finish")
            val score = if (coveredScore) metrics.coveredCodeScore else metrics.mutationScore
            val label = if (coveredScore) "covered score" else "score"
            if (score == null) {
                val why = if (coveredScore) "no covered mutants" else "no valid mutants"
                return GateDecision(NO_SCORE, "no score: $why")
            }
            val suffix = if (sampled) " (sampled)" else ""
            val shown = String.format(Locale.ROOT, "%.2f", score)
            return if (score >= breakAt) {
                GateDecision(PASS, "$label $shown >= break $breakAt$suffix")
            } else {
                GateDecision(BELOW_BREAK, "$label $shown < break $breakAt$suffix")
            }
        }
    }
}
