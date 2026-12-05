package pl.rynasiewicz.mutationtesting.config

import pl.rynasiewicz.mutationtesting.run.ExecutionPolicy

/** Variables an argv may use only when the adapter declares the capability that gives them meaning. */
object ArgvRules {
    private val gated = mapOf(
        "timeout" to Capability.MUTANT_TIMEOUT,
        "mutants" to Capability.MUTANT_TARGET,
    )

    /** The problem with [argv] for [adapter], or null. */
    fun problem(adapter: Adapter, argv: List<String>): String? {
        val declared = adapter.capabilities.orEmpty()
        for ((variable, capability) in gated) {
            if (capability in declared) continue
            if (uses(argv, variable)) {
                return "\${$variable} is used in an argv, but the adapter does not declare ${capability.wireName}"
            }
        }
        return null
    }

    /** Whether every run command of [adapter], OS overrides included, passes `${[variable]}`. */
    fun runUses(adapter: Adapter, variable: String): Boolean =
        listOfNotNull(adapter.run, adapter.windows?.run, adapter.unix?.run)
            .all { uses(it, variable) }

    /**
     * Problems in every command of [adapter], OS overrides included. A declared `sample` whose
     * run command never passes `${sample}` is one too: every run would be labelled sampled
     * while the adapter mutates everything.
     */
    fun problems(adapter: Adapter): List<String> =
        listOfNotNull(adapter, adapter.windows?.let(::asAdapter), adapter.unix?.let(::asAdapter))
            .flatMap { listOfNotNull(it.prepare, it.listTargets, it.describe, it.listImports, it.run, it.cleanup) }
            .mapNotNull { problem(adapter, it) ?: envInExecutable(it) }
            .distinct() + listOfNotNull(sampleProblem(adapter), jobsEnvProblem(adapter))

    /** `${env:...}` in argv[0] would let the environment choose the program, so it is refused. */
    private fun envInExecutable(argv: List<String>): String? =
        "An env reference in argv[0] (${argv.first()}) is not allowed: the executable must be fixed in the config".takeIf { argv.isNotEmpty() && ExecutionPolicy.hasEnvReference(argv.first()) }

    private fun jobsEnvProblem(adapter: Adapter): String? =
        if (Capability.PARALLEL_JOBS !in adapter.capabilities.orEmpty() && adapter.env.orEmpty().values.any { uses(listOf(it), "jobs") }) {
            "\${jobs} is used in an env value, but the adapter does not declare parallelJobs"
        } else {
            null
        }

    private fun sampleProblem(adapter: Adapter): String? =
        if (Capability.SAMPLE in adapter.capabilities.orEmpty() && !runUses(adapter, "sample")) {
            "The adapter declares sample, but its run command does not pass \${sample}"
        } else {
            null
        }

    /**
     * [argv] without every element using `${jobs}`, and without a bare flag right before it. Which flag
     * carries the job count is the config's business, so it is recognised by the variable, never by a name.
     */
    fun withoutJobs(argv: List<String>): List<String> {
        val dropped = argv.indices.filter { uses(listOf(argv[it]), "jobs") }.flatMap { i ->
            val flag = argv.getOrNull(i - 1)?.takeIf { it.startsWith("-") && !it.contains("=") }
            listOfNotNull(i, flag?.let { i - 1 })
        }.toSet()
        return argv.filterIndexed { i, _ -> i !in dropped }
    }

    private fun uses(argv: List<String>, variable: String) = argv.any { it.replace("\$\${", "").contains("\${$variable}") }

    private fun asAdapter(o: OsOverride) = Adapter(prepare = o.prepare, listTargets = o.listTargets, describe = o.describe, listImports = o.listImports, run = o.run, cleanup = o.cleanup)
}
