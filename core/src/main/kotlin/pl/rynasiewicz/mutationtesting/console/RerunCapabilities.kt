package pl.rynasiewicz.mutationtesting.console

import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.ArgvRules
import pl.rynasiewicz.mutationtesting.config.Capability

/**
 * What a rerun may rely on, as two rules that both read `mutantTarget` and must not be confused.
 * [singleMutant]: one mutant reaches the adapter through the `MUTATION_RERUN` file, so `mutantTarget` is enough.
 * [mutantIds]: several ids travel in `${mutants}` of the run argv, so that variable is needed too.
 * An audit run is not a rerun and does not read these (`AuditRun.supported`).
 */
class RerunCapabilities(val declared: Set<Capability>, private val idsInArgv: Boolean) {
    val singleMutant: Boolean get() = Capability.MUTANT_TARGET in declared

    val mutantIds: Boolean get() = singleMutant && idsInArgv

    /** Whether a set of undetected mutants reruns by id: targetable, and stable across runs. */
    val byIds: Boolean get() = mutantIds && Capability.STABLE_IDS in declared

    val fileTarget: Boolean get() = Capability.FILE_TARGET in declared

    companion object {
        fun of(adapter: Adapter?): RerunCapabilities =
            RerunCapabilities(adapter?.capabilities.orEmpty().toSet(), adapter != null && ArgvRules.runUses(adapter, "mutants"))

        /** [declared] as they are, with `${mutants}` available to every run argv. */
        fun of(declared: Set<Capability>): RerunCapabilities = RerunCapabilities(declared, idsInArgv = true)
    }
}
