package pl.rynasiewicz.mutationtesting.runconfig

import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.MutationConfig
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.Ownership
import java.nio.file.Path

/**
 * What a Project-view file or directory runs as: the workspace whose root encloses it most deeply
 * among those whose source or test globs match it (a directory, or a file no glob matches, goes to
 * the deepest root), and a target found from its globs. [discover] gives the workspace's targets and related tests
 * (`listTargets` or default discovery). A target with no related test produces nothing, so it
 * cannot be run from the Project view.
 */
class ProducerMatch(private val discover: (Workspace, Path) -> Discovery) {
    fun match(config: MutationConfig?, trusted: Boolean, projectRoot: Path, path: Path, directory: Boolean, generated: Boolean): RunSettings? {
        if (config == null || !trusted || generated) return null
        val file = path.toAbsolutePath().normalize()
        val enclosing = config.workspaces.orEmpty()
            .map { it to RunRequest.workspaceRoot(projectRoot, it) }
            .filter { (_, root) -> file.startsWith(root) }
        val (workspace, root) = Ownership.owner(enclosing, { (_, root) -> root.nameCount }) { (ws, root) ->
            directory || DefaultDiscovery.owns(ws, relative(root, file))
        } ?: return null
        val rel = relative(root, file)
        val target = when {
            directory -> directoryTarget(workspace, root, rel)
            isSource(workspace, rel) -> sourceTarget(workspace, root, rel)
            DefaultDiscovery.isCandidateTest(workspace, rel) && workspace.tests?.include != null -> testTarget(workspace, root, rel)
            else -> null
        } ?: return null
        val discovery = discover(workspace, root)
        if (target.split(TARGET_SEPARATOR).all { discovery.select(it).tests.isEmpty() }) return null
        return RunSettings(workspace = workspace.name, target = target.ifEmpty { null })
    }

    private fun relative(root: Path, file: Path) = root.relativize(file).joinToString(SEPARATOR) { it.toString() }

    private fun isSource(workspace: Workspace, rel: String) = DefaultDiscovery.isSource(workspace, rel)

    private fun sourceTarget(workspace: Workspace, root: Path, rel: String): String? {
        if (Capability.FILE_TARGET in workspace.adapter?.capabilities.orEmpty()) return rel
        return discover(workspace, root).targets.map { it.path }.filter { encloses(it, rel) }.maxByOrNull { it.length }
    }

    private fun testTarget(workspace: Workspace, root: Path, rel: String): String? =
        discover(workspace, root).targets.filter { target -> target.tests.any { it.path == rel } }.map { it.path }.sorted()
            .takeIf { it.isNotEmpty() }?.joinToString(TARGET_SEPARATOR)

    private fun directoryTarget(workspace: Workspace, root: Path, rel: String): String? =
        rel.takeIf { discover(workspace, root).targets.any { encloses(rel, it.path) } }

    companion object {
        private const val SEPARATOR = "/"
        private const val TARGET_SEPARATOR = ","

        private fun encloses(outer: String, inner: String) = outer.isEmpty() || inner == outer || inner.startsWith(outer + SEPARATOR)

        /** An existing configuration is the produced one when it names the same workspace and target. */
        fun sameAs(existing: RunSettings, produced: RunSettings) = existing.workspace == produced.workspace && existing.target == produced.target
    }
}
