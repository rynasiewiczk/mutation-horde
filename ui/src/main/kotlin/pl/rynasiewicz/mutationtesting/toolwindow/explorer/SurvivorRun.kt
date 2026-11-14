package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.console.RerunPlan
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings

/**
 * "Run Survivors": reruns the undetected mutants the Survivors pane lists for an entry, as Rerun
 * Failed does for a live run. The settings come from [RerunPlan], so the run is an unsampled subset
 * and never becomes the entry's last score. A stale entry still runs; the adapter skips ids that no
 * longer resolve.
 */
object SurvivorRun {
    const val TEXT = "Run Survivors"
    private const val DESCRIPTION = "Rerun only the selection's surviving mutants from its last run"

    /** [settings] is null exactly when [disabledReason] is set; [description] is the tooltip. */
    data class Plan(val settings: RunSettings?, val disabledReason: String?, val description: String)

    /**
     * [runReason] is why Run is disabled for the selection (null when it is not); [base] its Run
     * settings, which carry the target and the ticked tests.
     */
    fun plan(list: SurvivorList, runReason: String?, stale: Boolean, capabilities: Set<Capability>, base: RunSettings?): Plan {
        fun disabled(reason: String) = Plan(null, reason, reason)
        if (runReason != null) return disabled(runReason)
        if (base == null) return disabled("Select a folder or file to run")
        if (list.rows.isEmpty()) return disabled("Nothing to rerun: ${list.note ?: "no survivors"}")
        val byIds = Capability.MUTANT_TARGET in capabilities && Capability.STABLE_IDS in capabilities
        if (!byIds && Capability.FILE_TARGET !in capabilities) return disabled("The adapter takes neither mutant ids nor a file target")
        // The separator cannot be escaped, so a name holding it would split into wrong parts.
        val kept = list.rows.filter { RerunPlan.SEPARATOR !in (if (byIds) it.mutantId else it.file) }
        if (kept.isEmpty()) return disabled("Nothing to rerun: every survivor's name contains '${RerunPlan.SEPARATOR}'")
        val settings = if (byIds) RerunPlan.Mutants(kept.map { it.mutantId }, emptyList()).settings(base)
        else RerunPlan.Files(kept.map { it.file }.distinct(), emptyList()).settings(base)
        val description = if (stale) "$DESCRIPTION; the entry is stale, so some survivors may no longer exist" else DESCRIPTION
        return Plan(settings, null, description)
    }
}
