package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.LocatedError
import pl.rynasiewicz.mutationtesting.config.MutationConfig
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest
import java.nio.file.Path

/**
 * Everything one Explorer load found, as one immutable value: the config result, trust, the update notice and a
 * [WorkspaceView] per workspace. The panel builds it off the EDT and publishes it once, so a render never mixes two
 * loads. The only functions it reaches are the I/O-backed ones on [WorkspaceView] ([WorkspaceView.sourceHashes],
 * [WorkspaceView.deps]), which are named there and meant for pooled threads. The tree selection is not held here:
 * queries take it as an argument.
 *
 * [views] is empty unless the config loaded and the project is trusted, since targets are never listed otherwise
 * ([FirstRunView.listsTargets]). [config] is kept anyway, so a workspace can still be looked up.
 */
class ExplorerSession(
    val trusted: Boolean,
    val errors: List<LocatedError>,
    /** The version guard's refusal for the committed config; only meaningful when [errors] is not empty. */
    val versionRefusal: String?,
    val updateNotice: String?,
    private val config: MutationConfig?,
    views: List<WorkspaceView>,
    private val projectRoot: Path,
) {
    private val listed: List<WorkspaceView> = if (config != null && FirstRunView.listsTargets(trusted, hasConfig = true)) views else emptyList()
    private val byName: Map<String, WorkspaceView> = listed.associateBy { it.name }

    /** The tree's roots, one per workspace; empty while targets are not listed. */
    val roots: List<ExplorerRoot> = ExplorerModel.roots(listed)

    /** What the first-run view reads, from this load alone. */
    val firstRun: FirstRunView.Loaded =
        if (config == null || !FirstRunView.listsTargets(trusted, hasConfig = true)) {
            FirstRunView.Loaded(trusted, errors, versionRefusal, null, hasRuns = false)
        } else {
            val listing = FirstRunView.Listing(
                listed.flatMap { it.discovery.problems }, listed.firstNotNullOfOrNull { it.discovery.startFailure },
                roots.any { it.nodes.isNotEmpty() }, listed.firstOrNull()?.name,
            )
            FirstRunView.Loaded(trusted, errors, versionRefusal, listing, hasRuns = listed.any { it.history.entries.isNotEmpty() })
        }

    fun view(workspace: String): WorkspaceView? = byName[workspace]

    fun workspace(name: String): Workspace? = config?.workspaces.orEmpty().firstOrNull { it.name == name }

    fun adapterOf(name: String): Adapter? = workspace(name)?.adapter

    /** The workspace's directory; the project root itself when the workspace sits there. */
    fun workspaceRoot(name: String): Path = RunRequest.workspaceRoot(projectRoot, workspace(name) ?: error("No workspace named $name"))

    /** The directory of every configured workspace, in config order. */
    fun workspaceRoots(): List<Path> = config?.workspaces.orEmpty().map { RunRequest.workspaceRoot(projectRoot, it) }

    /** The same load with each workspace's dismissed "tests changed" keys taken from [dismissed]; nothing is re-read. */
    fun withDismissed(dismissed: (String) -> Set<String>): ExplorerSession =
        ExplorerSession(trusted, errors, versionRefusal, updateNotice, config, listed.map { it.copy(dismissed = dismissed(it.name)) }, projectRoot)
}
