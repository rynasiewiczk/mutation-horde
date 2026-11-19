package pl.rynasiewicz.mutationtesting.cli

import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.report.Metrics
import pl.rynasiewicz.mutationtesting.report.MutantState
import pl.rynasiewicz.mutationtesting.report.ReconciledRun
import java.util.Locale

/** The CI verdict of a run: an exit code and a one-line reason. Pure. */
data class GateDecision(val exitCode: Int, val reason: String) {
    companion object {
        const val PASS = 0
        const val BELOW_BREAK = 2
        const val OVER_MAX_SURVIVORS = 2
        const val NO_SCORE = 3
        const val INCOMPLETE = 4

        /** The `statusReason` prefix of a mutant dart_mutant tested although an ignore matched it; a guard report, not a failed mutant. */
        const val IGNORE_GUARD_REASON = "tested despite matching ignore"

        /** The metrics a diff run is judged on: a mutant tested despite an ignore (reported RuntimeError) counts as Ignored. */
        fun diffMetrics(run: ReconciledRun): Metrics? {
            if (run.partial) return null
            return Metrics.of(run.mutants.filter { it.state == MutantState.REPORTED }.map { runMutant ->
                val mutant = runMutant.mutant.mutant
                val reason = mutant.raw["statusReason"]?.asText().orEmpty()
                if (mutant.status == MutantStatus.RuntimeError && reason.startsWith(IGNORE_GUARD_REASON)) MutantStatus.Ignored else mutant.status
            })
        }

        /**
         * The Diff gate: the verdict of a diff run, whose mutants are all on changed lines. It counts undetected mutants
         * (Survived and NoCoverage, or Survived only under [coveredScore]) and compares the count with [maxSurvivors]; there
         * is no percentage. Without [maxSurvivors] the run is reported, not gated. No valid mutant passes, naming why; but a
         * run whose only mutants are RuntimeErrors is a broken harness and has no score, as in a full run.
         */
        fun decideDiff(metrics: Metrics, maxSurvivors: Int?, coveredScore: Boolean): GateDecision {
            if (metrics.valid == 0) {
                val runtime = metrics.count(MutantStatus.RuntimeError)
                if (runtime > 0) return GateDecision(NO_SCORE, "no score: $runtime runtime error(s) and no valid mutant on the changed lines")
                val compile = metrics.count(MutantStatus.CompileError)
                val ignored = metrics.count(MutantStatus.Ignored)
                if (compile + ignored == 0) return GateDecision(PASS, "no mutants on the changed lines (no coverage claimed)")
                return GateDecision(PASS, "no valid mutants on the changed lines: $compile compile errors, $ignored ignored (no coverage claimed)")
            }
            val missed = if (coveredScore) metrics.count(MutantStatus.Survived) else metrics.undetected
            val what = if (coveredScore) "surviving" else "undetected"
            if (maxSurvivors == null) return GateDecision(PASS, "diff run not gated: $missed $what on changed lines")
            return if (missed <= maxSurvivors) {
                GateDecision(PASS, "diff gate: $missed $what on changed lines <= max $maxSurvivors")
            } else {
                GateDecision(OVER_MAX_SURVIVORS, "diff gate: $missed $what on changed lines > max $maxSurvivors")
            }
        }

        /** The mutants [decideDiff] counts, one `file:line · mutator[ · replacement]` line each; empty for a partial run. */
        fun survivors(run: ReconciledRun, coveredScore: Boolean): List<String> {
            if (run.partial) return emptyList()
            return run.mutants.filter { it.state == MutantState.REPORTED }.map { it.mutant }.filter {
                it.mutant.status == MutantStatus.Survived || (!coveredScore && it.mutant.status == MutantStatus.NoCoverage)
            }.map {
                val replacement = it.mutant.replacement?.takeIf(String::isNotEmpty)?.let { r -> " · $r" }.orEmpty()
                "${it.file}:${it.mutant.location.start.line} · ${it.mutant.mutatorName}$replacement"
            }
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
