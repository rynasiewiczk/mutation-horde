package pl.rynasiewicz.mutationtesting.history

import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest
import java.nio.file.Path

/** The stored runs of this workspace, in the reports folder its `storage` names under the workspace's root within [projectRoot]. */
fun Workspace.history(projectRoot: Path): HistoryStore = historyAt(RunRequest.workspaceRoot(projectRoot, this))

/** The same store for a caller that already holds the workspace's root. */
fun Workspace.historyAt(workspaceRoot: Path): HistoryStore =
    HistoryStore(workspaceRoot.resolve(storage!!.reports!!), name!!, storage!!)
