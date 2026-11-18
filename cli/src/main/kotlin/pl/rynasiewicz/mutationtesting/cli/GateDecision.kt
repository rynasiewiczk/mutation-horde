package pl.rynasiewicz.mutationtesting.cli

import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.report.Metrics
import java.util.Locale

/** The CI verdict of a run: an exit code and a one-line reason. Pure. */
data class GateDecision(val exitCode: Int, val reason: String) {
    companion object {
        const val PASS = 0
        const val BELOW_BREAK = 2
        const val NO_SCORE = 3
        const val INCOMPLETE = 4

        /** A diff run with fewer valid mutants than this gates on "no undetected mutant", never on a score: 1 survivor in 3 is 66%, noise. */
        const val MIN_DIFF_MUTANTS = 5

        /**
         * The verdict of a diff run, whose mutants are all on changed lines. No valid mutant (a test-only change, or
         * lines nothing covers) passes and says no coverage. Any Survived or NoCoverage fails when a break is set;
         * from [MIN_DIFF_MUTANTS] valid mutants the score against the break decides instead.
         */
        fun decideDiff(metrics: Metrics, breakAt: Int?, coveredScore: Boolean): GateDecision {
            if (metrics.valid == 0) return GateDecision(PASS, "no mutants on the changed lines (no coverage)")
            val missed = if (coveredScore) metrics.count(MutantStatus.Survived) else metrics.undetected
            if (missed == 0) return GateDecision(PASS, "no Survived or NoCoverage mutants on the changed lines (${metrics.valid} tested)")
            if (breakAt == null) return GateDecision(PASS, "$missed undetected on the changed lines (no break threshold)")
            if (metrics.valid >= MIN_DIFF_MUTANTS) {
                val scored = decide(metrics, breakAt, coveredScore, sampled = false)
                return scored.copy(reason = "diff run: ${scored.reason}")
            }
            return GateDecision(BELOW_BREAK, "$missed undetected of ${metrics.valid} mutants on the changed lines (fewer than $MIN_DIFF_MUTANTS, so no score)")
        }

        /** A null score never passes; a sampled run gates but says so. */
        fun decide(metrics: Metrics, breakAt: Int?, coveredScore: Boolean, sampled: Boolean): GateDecision {
            val score = if (coveredScore) metrics.coveredCodeScore else metrics.mutationScore
            val label = if (coveredScore) "covered score" else "score"
            if (score == null) {
                val why = if (coveredScore) "no covered mutants" else "no valid mutants"
                return GateDecision(NO_SCORE, "no score: $why")
            }
            val suffix = if (sampled) " (sampled)" else ""
            val shown = String.format(Locale.ROOT, "%.2f", score)
            if (breakAt == null) return GateDecision(PASS, "$label $shown (no break threshold)$suffix")
            return if (score >= breakAt) {
                GateDecision(PASS, "$label $shown >= break $breakAt$suffix")
            } else {
                GateDecision(BELOW_BREAK, "$label $shown < break $breakAt$suffix")
            }
        }
    }
}
