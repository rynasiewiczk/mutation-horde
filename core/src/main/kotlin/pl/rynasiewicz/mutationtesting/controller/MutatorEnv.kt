package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.Workspace

/** The `MUTATION_MUTATORS` value: the workspace's mutator selection as JSON, for an adapter that honours it. */
object MutatorEnv {
    const val NAME = "MUTATION_MUTATORS"

    /** The JSON, or null when nothing is selected or the adapter lacks `mutatorSelection`. */
    fun value(workspace: Workspace): String? {
        val selection = workspace.mutators?.takeUnless { it.isEmpty() } ?: return null
        if (Capability.MUTATOR_SELECTION !in workspace.adapter?.capabilities.orEmpty()) return null
        return ConfigJson.mapper.writeValueAsString(selection)
    }

    /** True when a selection is configured but the adapter cannot honour it. */
    fun unsupported(workspace: Workspace): Boolean =
        workspace.mutators?.isEmpty() == false && Capability.MUTATOR_SELECTION !in workspace.adapter?.capabilities.orEmpty()
}
