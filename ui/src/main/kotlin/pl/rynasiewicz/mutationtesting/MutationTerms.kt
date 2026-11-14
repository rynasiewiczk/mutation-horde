package pl.rynasiewicz.mutationtesting

/** User-visible names for concepts with one term each, as recorded in tool/mutation/CONTEXT.md. */
object MutationTerms {
    const val JUMP_TO_SOURCE = "Jump to Source"
    const val PER_MUTANT_TIMEOUT = "Per-mutant timeout (seconds)"
    const val PARALLEL_JOBS = "Parallel jobs"
    const val RERUN_WIZARD = "Re-run Setup Wizard"
    const val UPDATE_ADAPTERS = "Update Adapters"

    fun label(term: String) = "$term:"
}
