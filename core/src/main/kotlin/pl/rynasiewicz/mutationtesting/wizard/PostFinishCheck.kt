package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.Os
import java.nio.file.Path

/**
 * What runs after [WizardFlow.finish]: loads the written config, then for each workspace probes the
 * prerequisites of the descriptor it was generated from and runs [WizardVerification]. The descriptor
 * comes from [WizardFlow.Finished.workspaces] by workspace name, never from the config's argv text:
 * two descriptors can share one adapter (pit-gradle and pit-maven are both `pit`).
 */
class PostFinishCheck(
    private val verification: WizardVerification,
    private val probe: VersionProbe = VersionProbe.process(),
    private val os: Os = Os.current(),
) {
    /** [setup] is the descriptor's setup argv for this OS. */
    data class WorkspaceReport(
        val name: String,
        val descriptor: AdapterDescriptor?,
        val prerequisites: List<PrerequisiteCheck.Result>,
        val setup: List<List<String>>,
        val verification: WizardVerification.Result,
    ) {
        val ok: Boolean
            get() = prerequisites.all { it.status == PrerequisiteCheck.Status.OK } &&
                verification is WizardVerification.Result.Checked && verification.steps.all { it.ok }
    }

    data class Report(val configErrors: List<String>, val workspaces: List<WorkspaceReport>) {
        /** False when anything failed, was missing or was skipped; the dialog then warns instead of informing. */
        val ok: Boolean get() = configErrors.isEmpty() && workspaces.all { it.ok }

        val text: String
            get() {
                if (configErrors.isNotEmpty()) return "The written configuration has errors:\n" + configErrors.joinToString("\n")
                val lines = mutableListOf<String>()
                for (ws in workspaces) {
                    lines += "${ws.name}:"
                    if (ws.descriptor == null) lines += "  $NO_DESCRIPTOR"
                    ws.prerequisites.filter { it.status != PrerequisiteCheck.Status.OK }.forEach {
                        lines += "  ${it.prerequisite.description}: ${it.status}${it.detail?.let { d -> " ($d)" }.orEmpty()}. ${it.hint}"
                    }
                    when (val result = ws.verification) {
                        is WizardVerification.Result.Skipped -> lines += "  Verification skipped: ${result.reason}"
                        is WizardVerification.Result.Checked -> result.steps.forEach { lines += "  ${if (it.ok) "OK" else "FAILED"} ${it.name}: ${it.message}" }
                    }
                }
                return lines.joinToString("\n")
            }
    }

    fun run(projectRoot: Path, finished: WizardFlow.Finished): Report {
        val loaded = try {
            ConfigLoader.load(projectRoot, emptyList())
        } catch (e: Exception) {
            return Report(listOf(e.message ?: e.toString()), emptyList())
        }
        val config = loaded.config ?: return Report(loaded.errors.map { it.toString() }.ifEmpty { listOf("the configuration could not be loaded") }, emptyList())
        val byName = finished.workspaces.associate { it.name to it.descriptor }
        val reports = config.workspaces.orEmpty().map { workspace ->
            val root = projectRoot.resolve(workspace.root ?: ".")
            val descriptor = byName[workspace.name]
            val before = descriptor?.let { PrerequisiteCheck.check(it, root, os, probe, beforeSetup = true) }.orEmpty()
            val setup = descriptor?.verifySetup(root, os).orEmpty()
            val result = verification.verify(workspace, root, setup)
            val prerequisites = if (descriptor != null && result is WizardVerification.Result.Checked) afterSetup(descriptor, root, before) else before
            WorkspaceReport(workspace.name.orEmpty(), descriptor, prerequisites, setup, result)
        }
        return Report(emptyList(), reports)
    }

    /**
     * Re-probes only the `satisfiedBy: setup` prerequisites once setup has run (or failed), so a file
     * setup just created is not reported MISSING; every other result is kept, never probed twice.
     */
    private fun afterSetup(descriptor: AdapterDescriptor, root: Path, before: List<PrerequisiteCheck.Result>): List<PrerequisiteCheck.Result> {
        val bySetup = descriptor.prerequisites.filter { it.satisfiedBy == SatisfiedBy.SETUP }
        if (bySetup.isEmpty()) return before
        val again = PrerequisiteCheck.check(descriptor.copy(prerequisites = bySetup), root, os, probe).associateBy { it.prerequisite.id }
        return before.map { again[it.prerequisite.id] ?: it }
    }

    private companion object {
        /** A custom adapter has no descriptor, so an empty prerequisite list means "not checked", not "all OK". */
        const val NO_DESCRIPTOR = "No bundled descriptor: prerequisites not checked."
    }
}
