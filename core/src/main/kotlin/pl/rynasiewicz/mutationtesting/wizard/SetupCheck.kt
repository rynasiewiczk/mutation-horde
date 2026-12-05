package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.run.ExecutionPolicy
import java.nio.file.Path

/**
 * "Check Setup": the bundled descriptor's [PrerequisiteCheck] for one adapter, by its id. Before the project is trusted only a
 * probe whose argv[0] is a program on `PATH` runs, never one the checked-out repo could supply.
 */
object SetupCheck {
    /** One row of the result dialog: what was checked, whether it passed, and the fix when it did not. */
    data class Row(val description: String, val status: PrerequisiteCheck.Status, val fixIt: String?, val detail: String?)

    /** [skipped] counts the probes left out because the project is not trusted. */
    data class Report(val title: String, val rows: List<Row>, val skipped: Int)

    /** The dialog title for [adapter]. */
    fun title(adapter: String) = "Setup Check: $adapter"

    /**
     * Before trust, a probe is held back when [ExecutionPolicy.mayRun] refuses any of its commands, i.e. it starts a program found
     * through the repo. An `${env:...}` argv[0] is never held: the probe resolves it from the user's own environment.
     */
    private fun held(tool: Prerequisite.Tool, trusted: Boolean): Boolean =
        !trusted && (listOf(tool.command) + tool.fallbackCommands).any {
            it.isNotEmpty() && !ExecutionPolicy.hasEnvReference(it.first()) && !ExecutionPolicy.mayRun(it, ExecutionPolicy.ArgvSource.BUNDLED_PROBE, trusted = false)
        }

    /** Null when [adapterId] names no bundled descriptor (a custom adapter has no checks to run). */
    fun run(
        adapterId: String,
        workspaceRoot: Path,
        trusted: Boolean,
        os: Os = Os.current(),
        probe: VersionProbe = VersionProbe.process(),
        descriptors: List<AdapterDescriptor> = AdapterDescriptors.bundled(),
    ): Report? {
        val descriptor = descriptors.firstOrNull { it.id == adapterId } ?: return null
        val kept = descriptor.prerequisites.filterNot { it is Prerequisite.Tool && held(it, trusted) }
        val results = PrerequisiteCheck.check(descriptor.copy(prerequisites = kept), workspaceRoot, os, probe)
        val rows = results.map { Row(it.prerequisite.description, it.status, it.hint.takeIf { _ -> it.status != PrerequisiteCheck.Status.OK }, it.detail) }
        return Report(title(adapterId), rows, descriptor.prerequisites.size - kept.size)
    }
}
