package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.console.RerunCapabilities
import pl.rynasiewicz.mutationtesting.console.RerunPlan
import pl.rynasiewicz.mutationtesting.console.RerunSelection
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings

/**
 * "Run Survivors": reruns the undetected mutants the Survivors pane lists for an entry, as Rerun
 * Failed does for a live run. The settings come from [RerunPlan], so the run is an unsampled subset
 * and never becomes the entry's last score. A stale entry still runs; the adapter skips ids that no
 * longer resolve, and survivors whose file is gone are left out here.
 */
object SurvivorRun {
    const val TEXT = "Run Survivors"
    private const val DESCRIPTION = "Rerun only the selection's surviving mutants from its last run"

    /** [settings] is null exactly when [disabledReason] is set; [description] is the tooltip. */
    data class Plan(val settings: RunSettings?, val disabledReason: String?, val description: String)

    /**
     * [runReason] is why Run is disabled for the selection (null when it is not); [base] its Run
     * settings, which carry the target and the ticked tests. [exists] says whether a workspace path
     * is still on disk.
     */
    fun plan(
        list: SurvivorList,
        runReason: String?,
        stale: Boolean,
        capabilities: RerunCapabilities,
        base: RunSettings?,
        exists: (String) -> Boolean = { true },
    ): Plan {
        fun disabled(reason: String) = Plan(null, reason, reason)
        if (runReason != null) return disabled(runReason)
        if (base == null) return disabled("Select a folder or file to run")
        if (list.rows.isEmpty()) return disabled("Nothing to rerun: ${list.note ?: ExplorerSurvivors.NO_SURVIVORS}")
        val candidates = list.rows.map { RerunSelection.Candidate(it.mutantId, it.file) }
        val picked = when (val result = RerunSelection.of(candidates, capabilities, exists)) {
            is RerunSelection.Refused -> return disabled(
                when (result.reason) {
                    RerunSelection.Refusal.NO_TARGETING, RerunSelection.Refusal.NO_CANDIDATES -> "The adapter takes neither mutant ids nor a file target"
                    RerunSelection.Refusal.ALL_DELETED -> "Nothing to rerun: every survivor's file was deleted"
                    RerunSelection.Refusal.ALL_UNSPLITTABLE -> "Nothing to rerun: every survivor's name contains '${RerunPlan.SEPARATOR}'"
                },
            )
            is RerunSelection.Chosen -> result
        }
        val byIds = picked.byIds
        val settings = picked.plan.settings(base)!!
        val notes = buildList {
            add(if (byIds) "${(picked.plan as RerunPlan.Mutants).ids.size} mutants" else "${(picked.plan as RerunPlan.Files).files.size} files (all their mutants)")
            if (stale) add("the target is outdated, so some survivors may no longer exist")
            list.entry?.let { e ->
                if (e.sampled) add("its last run was sampled, so unsampled survivors are not listed")
                if (e.testsRestricted) add("its last run used a selection of tests")
            }
            if (picked.missingFiles.isNotEmpty()) add("skipped, file deleted: ${picked.missingFiles.joinToString(", ")}")
            if (picked.unsplittable.isNotEmpty()) add("skipped, name contains '${RerunPlan.SEPARATOR}': ${picked.unsplittable.joinToString(" ")}")
        }
        return Plan(settings, null, "$DESCRIPTION: ${notes.joinToString("; ")}")
    }
}
