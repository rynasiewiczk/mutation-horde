package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings

/** The run settings the Explorer's Run and Run Outdated actions start. */
internal object ExplorerRunSettings {
    /**
     * The run settings for [target], or null when no test would run (no related test, or all unticked).
     * Nothing unticked leaves `${tests}` to discovery; unticking some passes the rest as a selection.
     */
    fun settings(workspace: String, target: String, discovery: Discovery, unticked: Set<String>): RunSettings? {
        val kept = discovery.select(target).tests - unticked
        if (kept.isEmpty()) return null
        val base = RunSettings(workspace = workspace, target = target)
        if (unticked.isEmpty()) return base
        return base.copy(tests = kept.joinToString(RunRequest.TESTS_SEPARATOR), testsRestricted = true)
    }

    /** One run of every file below [nodes] that needs one; null when nothing does. */
    fun staleSettings(workspace: String, nodes: List<ExplorerNode>): RunSettings? =
        ExplorerBadges.staleTargets(nodes)?.let { RunSettings(workspace = workspace, target = it) }
}
