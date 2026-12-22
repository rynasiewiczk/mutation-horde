package pl.rynasiewicz.mutationtesting

/** User-visible names for concepts with one term each, as recorded in CONTEXT.md at the repository root. */
object MutationTerms {
    const val FEATURE_NAME = "Mutation Explorer"

    /** The Settings | Tools page; the tool window stays [FEATURE_NAME]. */
    const val SETTINGS_NAME = "Mutation Settings"

    /** Persisted by the IDE in notification settings, so it never changes; only its display name does. */
    const val NOTIFICATION_GROUP_ID = "Mutation Test Runner"

    const val CONFIGURABLE_ID = "pl.rynasiewicz.mutationtestrunner.config"

    const val JUMP_TO_SOURCE = "Jump to Source"
    const val PER_MUTANT_TIMEOUT = "Per-mutant timeout (seconds)"
    const val PARALLEL_JOBS = "Parallel jobs"
    const val RERUN_WIZARD = "Re-run Setup Wizard"
    const val UPDATE_ADAPTERS = "Update Adapters"

    fun label(term: String) = "$term:"
}
