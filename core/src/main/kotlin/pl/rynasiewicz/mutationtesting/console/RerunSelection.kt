package pl.rynasiewicz.mutationtesting.console

/**
 * Which of a set of mutants a rerun passes to the adapter, and how: by id when [RerunCapabilities.byIds], else by
 * the files that held them. The one rule behind Rerun Failed and Run Survivors; each caller words its own messages
 * from the [Chosen] counts or the [Refusal].
 */
object RerunSelection {
    /** A mutant to rerun: its [id] and the workspace-relative [file] that holds it. */
    data class Candidate(val id: String, val file: String)

    sealed interface Result

    /**
     * [plan] is a [RerunPlan.Mutants] or [RerunPlan.Files], with [RerunPlan.skipped] left empty. [missingFiles] (distinct)
     * and [unsplittable] (distinct names: ids when [byIds], else paths) are what was left out.
     */
    data class Chosen(val plan: RerunPlan, val byIds: Boolean, val missingFiles: List<String>, val unsplittable: List<String>) : Result

    data class Refused(val reason: Refusal) : Result

    enum class Refusal { NO_CANDIDATES, NO_TARGETING, ALL_DELETED, ALL_UNSPLITTABLE }

    /** [exists] tells whether a workspace-relative file is still there. */
    fun of(candidates: List<Candidate>, capabilities: RerunCapabilities, exists: (String) -> Boolean): Result {
        val byIds = capabilities.byIds
        if (!byIds && !capabilities.fileTarget) return Refused(Refusal.NO_TARGETING)
        if (candidates.isEmpty()) return Refused(Refusal.NO_CANDIDATES)
        val (present, gone) = candidates.partition { exists(it.file) }
        if (present.isEmpty()) return Refused(Refusal.ALL_DELETED)
        // The separator cannot be escaped, so a name holding it would split into wrong parts.
        val (kept, unsplittable) = present.partition { RerunPlan.SEPARATOR !in (if (byIds) it.id else it.file) }
        if (kept.isEmpty()) return Refused(Refusal.ALL_UNSPLITTABLE)
        val plan = if (byIds) RerunPlan.Mutants(kept.map { it.id }, emptyList()) else RerunPlan.Files(kept.map { it.file }.distinct(), emptyList())
        return Chosen(plan, byIds, gone.map { it.file }.distinct(), unsplittable.map { if (byIds) it.id else it.file }.distinct())
    }
}
