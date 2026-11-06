package pl.rynasiewicz.mutationtesting.runconfig

import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.JavaProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.RunContext
import pl.rynasiewicz.mutationtesting.controller.RunSlots
import pl.rynasiewicz.mutationtesting.controller.CaptureOutcome
import pl.rynasiewicz.mutationtesting.controller.Watch
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.LearnedMapping
import pl.rynasiewicz.mutationtesting.discovery.RelatedTests
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import java.nio.file.Path

/** A workspace's targets and related tests as the IDE sees them: `listTargets` or default discovery, plus learned links. */
object WorkspaceDiscovery {
    fun of(slots: RunSlots, workspace: Workspace, root: Path): Discovery = RelatedTests(
        DefaultDiscovery,
        learned = { ws, wsRoot -> learned(ws, wsRoot) },
    ) {
        val runner = CommandRunner(JavaProcessLauncher(), slots, NoLock)
        when (val outcome = runner.listTargets(it, RunContext(root, emptyMap(), System::getenv), Silent)) {
            is CaptureOutcome.Printed -> Discovery.fromListTargets(outcome.output)
            else -> Discovery(emptyList(), emptyList())
        }
    }.of(workspace, root)

    private fun learned(workspace: Workspace, root: Path) = workspace.storage?.reports?.let { reports ->
        val history = HistoryStore(root.resolve(reports), workspace.name!!, workspace.storage)
        LearnedMapping(root, workspace.adapter?.reportRoot)
            .learn(history, workspace.tests?.learn != false, Watch.fingerprint(root, workspace.watch.orEmpty())).links
    }.orEmpty()
}
