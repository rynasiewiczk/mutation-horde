package pl.rynasiewicz.mutationtesting.console

import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.report.MutantState
import pl.rynasiewicz.mutationtesting.report.ReconciledRun
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings

/** What the last run left for Rerun Failed: its reconciled mutants (null when it produced none) and whether a save invalidated it. */
data class LastRun(val run: ReconciledRun?, val invalid: Boolean)

/**
 * What Rerun Failed reruns: Stryker's undetected set (Survived + NoCoverage), whatever `statusMap`
 * shows, so the presentation mapping never changes what is re-mutated. Single ids only when the
 * adapter's ids are both targetable and stable across runs; otherwise the files that held them.
 */
sealed interface RerunPlan {
    data class Files(val files: List<String>, val skipped: List<String>) : RerunPlan {
        fun settings(base: RunSettings) = rerun(base).copy(target = files.joinToString(SEPARATOR))
    }

    data class Mutants(val ids: List<String>, val skipped: List<String>) : RerunPlan {
        fun settings(base: RunSettings) = rerun(base).copy(mutants = ids.joinToString(SEPARATOR))
    }

    data class Disabled(val reason: String) : RerunPlan

    companion object {
        private const val SEPARATOR = ","
        private val UNDETECTED = setOf(MutantStatus.Survived, MutantStatus.NoCoverage)

        /** [exists] tells whether a workspace-relative file is still there. */
        fun of(last: LastRun, capabilities: Set<Capability>, exists: (String) -> Boolean): RerunPlan {
            val run = last.run ?: return Disabled("the last run produced no result")
            if (run.partial) return Disabled("the last run was partial")
            if (last.invalid) return Disabled("the last run was invalid")
            val undetected = run.mutants.filter { it.state == MutantState.REPORTED && it.mutant.mutant.status in UNDETECTED }.map { it.mutant }
            val (kept, gone) = undetected.partition { exists(it.file) }
            if (kept.isEmpty()) return Disabled("nothing undetected to rerun")
            val skipped = gone.map { it.file }.distinct().map { "Skipped $it: the file no longer exists" }
            return if (Capability.MUTANT_TARGET in capabilities && Capability.STABLE_IDS in capabilities) {
                Mutants(kept.map { it.mutant.id }, skipped)
            } else {
                Files(kept.map { it.file }.distinct(), skipped)
            }
        }

        /** A rerun never samples and is stored as a subset. */
        private fun rerun(base: RunSettings) = base.copy(sample = null, subset = true)
    }
}
