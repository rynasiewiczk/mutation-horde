package pl.rynasiewicz.mutationtesting.console

import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.report.MutantState
import pl.rynasiewicz.mutationtesting.report.ReconciledRun
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings

/** What the last run left for Rerun Failed: its reconciled mutants (null when it produced none) and whether a save invalidated it. */
data class LastRun(val run: ReconciledRun?, val invalid: Boolean)

/**
 * What Rerun Failed reruns: Stryker's undetected set (Survived + NoCoverage), whatever `statusMap`
 * shows, so the presentation mapping never changes what is re-mutated. Single ids only when the
 * adapter's ids are both targetable and stable across runs; otherwise the files that held them, and
 * only when the adapter accepts a file target.
 */
sealed interface RerunPlan {
    /** The run this plan stands for, built on [base]; null for [Disabled]. */
    fun settings(base: RunSettings): RunSettings?

    /** Why nothing runs; null unless [Disabled]. */
    val disabledReason: String? get() = null

    /** The lines shown before the run starts, for what the plan left out. */
    val skippedNotes: List<String> get() = emptyList()

    data class Files(val files: List<String>, val skipped: List<String>) : RerunPlan {
        override fun settings(base: RunSettings) = rerun(base).copy(target = files.joinToString(SEPARATOR))

        override val skippedNotes: List<String> get() = skipped
    }

    data class Mutants(val ids: List<String>, val skipped: List<String>) : RerunPlan {
        override fun settings(base: RunSettings) = rerun(base).copy(mutants = ids.joinToString(SEPARATOR))

        override val skippedNotes: List<String> get() = skipped
    }

    /**
     * One mutant rerun alone: its tests are the ones that covered it, and the adapter gets the id and
     * the text its span must still hold through [RunSettings.rerunOriginal] and the `MUTATION_RERUN` file the controller writes.
     */
    data class Mutant(val id: String, val file: String, val original: String, val tests: List<String>, val flaky: List<String> = emptyList()) : RerunPlan {
        /** [flaky] are the run's flaky test ids, so the rerun's baseline tolerates them as the run's did. */
        override fun settings(base: RunSettings) = rerun(base).copy(
            target = file,
            tests = tests.joinToString(RunRequest.TESTS_SEPARATOR),
            testsRestricted = true,
            mutants = id,
            rerunOriginal = original,
            rerunFlaky = flaky,
        )
    }

    data class Disabled(val reason: String) : RerunPlan {
        override fun settings(base: RunSettings): RunSettings? = null

        override val disabledReason: String get() = reason
    }

    companion object {
        const val SEPARATOR = ","
        private val UNDETECTED = setOf(MutantStatus.Survived, MutantStatus.NoCoverage)

        /** [exists] tells whether a workspace-relative file is still there. */
        fun of(last: LastRun, capabilities: RerunCapabilities, exists: (String) -> Boolean): RerunPlan {
            val run = last.run ?: return Disabled("the last run produced no result")
            if (run.partial) return Disabled("the last run was partial")
            if (last.invalid) return Disabled("the last run was invalid")
            val undetected = run.mutants.filter { it.state == MutantState.REPORTED && it.mutant.mutant.status in UNDETECTED }.map { it.mutant }
            val candidates = run.mutants.filter { it.state == MutantState.REPORTED && it.mutant.mutant.status in UNDETECTED }
                .map { RerunSelection.Candidate(it.mutant.mutant.id, it.mutant.file) }
            return when (val picked = RerunSelection.of(candidates, capabilities, exists)) {
                is RerunSelection.Refused -> Disabled(
                    if (picked.reason == RerunSelection.Refusal.NO_TARGETING) "the adapter takes neither mutant ids nor a file target" else "nothing undetected to rerun",
                )
                is RerunSelection.Chosen -> {
                    val skipped = picked.missingFiles.map { "Skipped $it: the file no longer exists" } + picked.unsplittable.map {
                        if (picked is RerunSelection.ByIds) "Skipped mutant $it: its id contains '$SEPARATOR'" else "Skipped $it: its path contains '$SEPARATOR'"
                    }
                    when (picked) {
                        is RerunSelection.ByIds -> picked.plan.copy(skipped = skipped)
                        is RerunSelection.ByFiles -> picked.plan.copy(skipped = skipped)
                    }
                }
            }
        }

        /** The statuses a single mutant may be rerun from: a Survived or Timeout mutant is a question the tests may now answer. */
        val RERUNNABLE = setOf(MutantStatus.Survived, MutantStatus.Timeout)

        /**
         * The plan for rerunning one mutant of [file]. With `mutantTarget` alone it is [Mutant]; without
         * it the whole file reruns, as for any adapter that takes a file target. [unsavedBuffer] says the
         * file has an editor buffer not yet on disk, which the rerun would never see.
         */
        fun ofMutant(
            status: MutantStatus,
            id: String,
            file: String,
            original: String,
            tests: List<String>,
            capabilities: RerunCapabilities,
            unsavedBuffer: Boolean,
            flaky: List<String> = emptyList(),
            exists: (String) -> Boolean,
        ): RerunPlan {
            if (status !in RERUNNABLE) return Disabled("only a Survived or Timeout mutant can be rerun")
            if (!exists(file)) return Disabled("$file no longer exists")
            if (unsavedBuffer) return Disabled("$file has unsaved changes; save it first")
            if (capabilities.singleMutant) {
                if (tests.isEmpty()) return Disabled("nothing covers this mutant")
                return Mutant(id, file, original, tests, flaky)
            }
            if (capabilities.fileTarget) return Files(listOf(file), emptyList())
            return Disabled("the adapter takes neither a mutant nor a file target")
        }

        /** A rerun never samples and is stored as a subset; [RunRequest.of] keeps a subset run unsampled. */
        private fun rerun(base: RunSettings) = base.copy(sample = null, subset = true)
    }
}
