package pl.rynasiewicz.mutationtesting.config

/** Variables an argv may use only when the adapter declares the capability that gives them meaning. */
object ArgvRules {
    private val gated = mapOf(
        "timeout" to Capability.MUTANT_TIMEOUT,
        "mutants" to Capability.MUTANT_TARGET,
    )
    private val capabilityNames = mapOf(
        Capability.MUTANT_TIMEOUT to "mutantTimeout",
        Capability.MUTANT_TARGET to "mutantTarget",
    )

    /** The problem with [argv] for [adapter], or null. */
    fun problem(adapter: Adapter, argv: List<String>): String? {
        val declared = adapter.capabilities.orEmpty()
        for ((variable, capability) in gated) {
            if (capability in declared) continue
            if (argv.any { it.replace("\$\${", "").contains("\${$variable}") }) {
                return "\${$variable} is used in an argv, but the adapter does not declare ${capabilityNames.getValue(capability)}"
            }
        }
        return null
    }

    /** Problems in every command of [adapter], OS overrides included. */
    fun problems(adapter: Adapter): List<String> =
        listOfNotNull(adapter, adapter.windows?.let(::asAdapter), adapter.unix?.let(::asAdapter))
            .flatMap { listOfNotNull(it.prepare, it.listTargets, it.run, it.cleanup) }
            .mapNotNull { problem(adapter, it) }
            .distinct()

    private fun asAdapter(o: OsOverride) = Adapter(prepare = o.prepare, listTargets = o.listTargets, run = o.run, cleanup = o.cleanup)
}
