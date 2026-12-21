package pl.rynasiewicz.mutationtesting.runconfig

import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.JavaProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.RunContext
import pl.rynasiewicz.mutationtesting.controller.RunSlots
import pl.rynasiewicz.mutationtesting.controller.CaptureOutcome
import pl.rynasiewicz.mutationtesting.controller.DepsCheck
import pl.rynasiewicz.mutationtesting.controller.ImportGraph
import pl.rynasiewicz.mutationtesting.controller.Watch
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.LearnedMapping
import pl.rynasiewicz.mutationtesting.discovery.RelatedTests
import pl.rynasiewicz.mutationtesting.history.historyAt
import java.nio.file.Files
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
            else -> discovered(outcome)
        }
    }.of(workspace, root)

    /** The empty discovery for a `listTargets` that gave no targets, carrying its start failure when it had one. */
    internal fun discovered(outcome: CaptureOutcome): Discovery =
        Discovery(emptyList(), emptyList(), problems = listOf(failure(outcome)), startFailure = (outcome as? CaptureOutcome.ConfigProblem)?.startFailure)

    /** Why `listTargets` gave no targets, so an empty workspace in the Explorer says so instead of showing nothing. */
    internal fun failure(outcome: CaptureOutcome): String = when (outcome) {
        is CaptureOutcome.Failed -> "listTargets failed (exit ${outcome.exitCode}); the adapter may be missing or not built"
        is CaptureOutcome.TimedOut -> "listTargets timed out"
        is CaptureOutcome.ConfigProblem -> "listTargets: ${outcome.message}"
        is CaptureOutcome.Printed -> "listTargets printed nothing usable"
    }

    /**
     * The opt-in transitive-import check for one target path, or null when `staleness.transitiveDepth`
     * is unset or the adapter gives no usable `listImports` output.
     */
    fun deps(slots: RunSlots, workspace: Workspace, root: Path): ((String) -> DepsCheck)? {
        val depth = workspace.staleness?.transitiveDepth ?: return null
        val runner = CommandRunner(JavaProcessLauncher(), slots, NoLock)
        val printed = runner.listImports(workspace, RunContext(root, emptyMap(), System::getenv), Silent) as? CaptureOutcome.Printed ?: return null
        val graph = ImportGraph.parse(printed.output).ifEmpty { return null }
        val modifiedAfter = { path: String, millis: Long ->
            runCatching { Files.getLastModifiedTime(root.resolve(path)).toMillis() > millis }.getOrDefault(false)
        }
        return { target -> DepsCheck(setOf(target), depth, { graph[it].orEmpty() }, modifiedAfter) }
    }

    private fun learned(workspace: Workspace, root: Path) = workspace.storage?.reports?.let { reports ->
        val history = workspace.historyAt(root)
        LearnedMapping(root, workspace.adapter?.reportRoot)
            .learn(history, workspace.tests?.learn != false, Watch.fingerprint(root, workspace.watch.orEmpty())).links
    }.orEmpty()
}
