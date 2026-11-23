package pl.rynasiewicz.mutationtesting.config

/**
 * A config the wizard wrote before `ignores` and `baselineRuns` were capabilities declares `audit` for dart_mutant,
 * the only adapter that then read ignores and `MUTATION_BASELINE_RUNS`. Such an adapter keeps both, so an older
 * config behaves as it did; a new descriptor must declare them (a descriptor with `audit` alone is refused).
 */
object LegacyCapabilities {
    fun apply(config: MutationConfig): MutationConfig = config.copy(workspaces = config.workspaces?.map { ws ->
        val adapter = ws.adapter
        val caps = adapter?.capabilities
        if (adapter == null || caps == null || Capability.AUDIT !in caps) return@map ws
        ws.copy(adapter = adapter.copy(capabilities = caps + listOf(Capability.IGNORES, Capability.BASELINE_RUNS).filter { it !in caps }))
    })
}
