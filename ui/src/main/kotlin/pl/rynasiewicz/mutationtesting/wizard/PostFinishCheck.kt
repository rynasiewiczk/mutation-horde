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
    /** [setup] is the descriptor's setup argv for this OS; [verification] is null for a custom adapter's unknown commands. */
    data class WorkspaceReport(
        val name: String,
        val descriptor: AdapterDescriptor?,
        val prerequisites: List<PrerequisiteCheck.Result>,
        val setup: List<List<String>>,
        val verification: WizardVerification.Result,
    )

    data class Report(val configErrors: List<String>, val workspaces: List<WorkspaceReport>)

    fun run(projectRoot: Path, finished: WizardFlow.Finished): Report {
        val loaded = ConfigLoader.load(projectRoot, emptyList())
        val config = loaded.config ?: return Report(loaded.errors.map { it.toString() }, emptyList())
        val byName = finished.workspaces.associate { it.name to it.descriptor }
        val reports = config.workspaces.orEmpty().map { workspace ->
            val root = projectRoot.resolve(workspace.root ?: ".")
            val descriptor = byName[workspace.name]
            val prerequisites = descriptor?.let { PrerequisiteCheck.check(it, root, os, probe) }.orEmpty()
            val setup = descriptor?.verifySetup(root, os).orEmpty()
            WorkspaceReport(workspace.name.orEmpty(), descriptor, prerequisites, setup, verification.verify(workspace, root, setup))
        }
        return Report(emptyList(), reports)
    }
}
