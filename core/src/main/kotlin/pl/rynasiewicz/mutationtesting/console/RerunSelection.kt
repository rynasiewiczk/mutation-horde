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
     * [plan] has [RerunPlan.skipped] empty. [missingFiles] (distinct) and [unsplittable] (distinct names: ids when
     * [ByIds], else paths) are what was left out.
     */
    sealed interface Chosen : Result {
        val plan: RerunPlan
        val missingFiles: List<String>
        val unsplittable: List<String>
    }

    data class ByIds(override val plan: RerunPlan.Mutants, override val missingFiles: List<String>, override val unsplittable: List<String>) : Chosen

    data class ByFiles(override val plan: RerunPlan.Files, override val missingFiles: List<String>, override val unsplittable: List<String>) : Chosen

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
        val missing = gone.map { it.file }.distinct()
        val left = unsplittable.map { if (byIds) it.id else it.file }.distinct()
        return if (byIds) ByIds(RerunPlan.Mutants(kept.map { it.id }, emptyList()), missing, left)
        else ByFiles(RerunPlan.Files(kept.map { it.file }.distinct(), emptyList()), missing, left)
    }
}
