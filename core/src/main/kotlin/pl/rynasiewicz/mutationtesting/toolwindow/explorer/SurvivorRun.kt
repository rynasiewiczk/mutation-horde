package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.console.RerunPlan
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
        capabilities: Set<Capability>,
        base: RunSettings?,
        exists: (String) -> Boolean = { true },
    ): Plan {
        fun disabled(reason: String) = Plan(null, reason, reason)
        if (runReason != null) return disabled(runReason)
        if (base == null) return disabled("Select a folder or file to run")
        if (list.rows.isEmpty()) return disabled("Nothing to rerun: ${list.note ?: ExplorerSurvivors.NO_SURVIVORS}")
        val byIds = Capability.MUTANT_TARGET in capabilities && Capability.STABLE_IDS in capabilities
        if (!byIds && Capability.FILE_TARGET !in capabilities) return disabled("The adapter takes neither mutant ids nor a file target")
        val (present, deleted) = list.rows.partition { exists(it.file) }
        if (present.isEmpty()) return disabled("Nothing to rerun: every survivor's file was deleted")
        // The separator cannot be escaped, so a name holding it would split into wrong parts.
        val (kept, unsplittable) = present.partition { RerunPlan.SEPARATOR !in (if (byIds) it.mutantId else it.file) }
        if (kept.isEmpty()) return disabled("Nothing to rerun: every survivor's name contains '${RerunPlan.SEPARATOR}'")
        val files = kept.map { it.file }.distinct()
        val settings = if (byIds) RerunPlan.Mutants(kept.map { it.mutantId }, emptyList()).settings(base)
        else RerunPlan.Files(files, emptyList()).settings(base)
        val notes = buildList {
            add(if (byIds) "${kept.size} mutants" else "${files.size} files (all their mutants)")
            if (stale) add("the target is outdated, so some survivors may no longer exist")
            list.entry?.let { e ->
                if (e.sampled) add("its last run was sampled, so unsampled survivors are not listed")
                if (e.testsRestricted) add("its last run used a selection of tests")
            }
            if (deleted.isNotEmpty()) add("skipped, file deleted: ${deleted.map { it.file }.distinct().joinToString(", ")}")
            if (unsplittable.isNotEmpty()) {
                val names = unsplittable.map { if (byIds) it.mutantId else it.file }.distinct()
                add("skipped, name contains '${RerunPlan.SEPARATOR}': ${names.joinToString(" ")}")
            }
        }
        return Plan(settings, null, "$DESCRIPTION: ${notes.joinToString("; ")}")
    }
}
