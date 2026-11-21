package pl.rynasiewicz.mutationtesting.console

import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.ArgvRules
import pl.rynasiewicz.mutationtesting.config.Capability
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
    data class Files(val files: List<String>, val skipped: List<String>) : RerunPlan {
        fun settings(base: RunSettings) = rerun(base).copy(target = files.joinToString(SEPARATOR))
    }

    data class Mutants(val ids: List<String>, val skipped: List<String>) : RerunPlan {
        fun settings(base: RunSettings) = rerun(base).copy(mutants = ids.joinToString(SEPARATOR))
    }

    /**
     * One mutant rerun alone: its tests are the ones that covered it, and the adapter gets the id and
     * the text its span must still hold through [RunSettings.extraArgv], which a static argv cannot carry.
     */
    data class Mutant(val id: String, val file: String, val original: String, val tests: List<String>, val flakyFile: String? = null) : RerunPlan {
        /** [flakyFile] names the run's flaky tests (a JSON list), so the rerun's baseline tolerates them as the run's did. */
        fun settings(base: RunSettings) = rerun(base).copy(
            target = file,
            tests = tests.joinToString(RunRequest.TESTS_SEPARATOR),
            testsRestricted = true,
            mutants = id,
            extraArgv = flakyFile?.let { listOf("--flaky", it) }.orEmpty() + listOf("--mutant", id, "--original", original),
        )
    }

    data class Disabled(val reason: String) : RerunPlan

    companion object {
        const val SEPARATOR = ","
        private val UNDETECTED = setOf(MutantStatus.Survived, MutantStatus.NoCoverage)

        /**
         * The capabilities a rerun may rely on: [adapter]'s declared ones, without `mutantTarget`
         * when no run argv passes `${mutants}`, since the ids would never reach the adapter.
         */
        fun capabilities(adapter: Adapter?): Set<Capability> {
            val declared = adapter?.capabilities.orEmpty().toSet()
            return if (adapter != null && ArgvRules.runUses(adapter, "mutants")) declared else declared - Capability.MUTANT_TARGET
        }

        /** [exists] tells whether a workspace-relative file is still there. */
        fun of(last: LastRun, capabilities: Set<Capability>, exists: (String) -> Boolean): RerunPlan {
            val run = last.run ?: return Disabled("the last run produced no result")
            if (run.partial) return Disabled("the last run was partial")
            if (last.invalid) return Disabled("the last run was invalid")
            val undetected = run.mutants.filter { it.state == MutantState.REPORTED && it.mutant.mutant.status in UNDETECTED }.map { it.mutant }
            val byIds = Capability.MUTANT_TARGET in capabilities && Capability.STABLE_IDS in capabilities
            if (!byIds && Capability.FILE_TARGET !in capabilities) return Disabled("the adapter takes neither mutant ids nor a file target")
            val (present, gone) = undetected.partition { exists(it.file) }
            // The separator cannot be escaped, so a name holding it would split into wrong parts.
            val (kept, unsplittable) = present.partition { SEPARATOR !in (if (byIds) it.mutant.id else it.file) }
            if (kept.isEmpty()) return Disabled("nothing undetected to rerun")
            val skipped = gone.map { it.file }.distinct().map { "Skipped $it: the file no longer exists" } +
                unsplittable.map { if (byIds) "Skipped mutant ${it.mutant.id}: its id contains '$SEPARATOR'" else "Skipped ${it.file}: its path contains '$SEPARATOR'" }.distinct()
            return if (byIds) Mutants(kept.map { it.mutant.id }, skipped) else Files(kept.map { it.file }.distinct(), skipped)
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
            capabilities: Set<Capability>,
            unsavedBuffer: Boolean,
            flakyFile: String? = null,
            exists: (String) -> Boolean,
        ): RerunPlan {
            if (status !in RERUNNABLE) return Disabled("only a Survived or Timeout mutant can be rerun")
            if (!exists(file)) return Disabled("$file no longer exists")
            if (unsavedBuffer) return Disabled("$file has unsaved changes; save it first")
            if (Capability.MUTANT_TARGET in capabilities) {
                if (tests.isEmpty()) return Disabled("nothing covers this mutant")
                return Mutant(id, file, original, tests, flakyFile)
            }
            if (Capability.FILE_TARGET in capabilities) return Files(listOf(file), emptyList())
            return Disabled("the adapter takes neither a mutant nor a file target")
        }

        /** A rerun never samples and is stored as a subset; [RunRequest.of] keeps a subset run unsampled. */
        private fun rerun(base: RunSettings) = base.copy(sample = null, subset = true)
    }
}
