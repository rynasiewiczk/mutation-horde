package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.console.RelatedTest
import pl.rynasiewicz.mutationtesting.console.RerunCapabilities
import pl.rynasiewicz.mutationtesting.console.RerunPlan
import pl.rynasiewicz.mutationtesting.report.ReportPaths
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings
import java.nio.file.Path

/**
 * What the Explorer's actions can do for the selected [node] of [workspace]: Run, Audit Ignores, Run
 * Survivors and Re-run this mutant, each read through the same adapter, discovery and ticked tests, so
 * no action re-joins the selection with the loaded config on its own. [adapter] is the workspace's,
 * looked up once by the caller; [unticked] are the related tests the user switched off.
 */
class ExplorerSelection(
    val workspace: String,
    private val workspaceRoot: Path,
    private val adapter: Adapter?,
    private val view: WorkspaceView,
    val node: ExplorerNode,
    private val unticked: Set<String>,
    /** Asked when an action is decided, not read from [view], so a run that starts or ends after the last reload counts. */
    private val isRunning: () -> Boolean = { view.running },
) {
    /** What the Run action can see: whether a target is selected, its related tests, those still ticked, and whether a run is going. */
    data class RunState(val selected: Boolean, val relatedTests: Int, val keptTests: Int, val running: Boolean = false)

    private val capabilities get() = adapter?.capabilities.orEmpty().toSet()

    /** The Run settings of the selection, or null when no test would run. */
    fun run(): RunSettings? = ExplorerRunSettings.settings(workspace, node.path, view.discovery, unticked)

    /** Why Run (and every action built on it) is disabled, as a sentence naming what to do; null when it is available. */
    val runDisabledReason: String?
        get() {
            val related = node.tests.map { it.path }
            return disabledReason(RunState(true, related.size, (related - unticked).size, isRunning()))
        }

    /** Whether "Audit Ignores" is shown at all for this workspace's adapter. */
    val auditOffered: Boolean get() = AuditRun.offered(capabilities)

    fun audit(): AuditRun.Plan = AuditRun.plan(run(), runDisabledReason, capabilities)

    fun survivorRun(list: SurvivorList, exists: (String) -> Boolean): SurvivorRun.Plan =
        SurvivorRun.plan(list, runDisabledReason, node.staleness.reason.stale, RerunCapabilities.of(adapter), run(), exists)

    /**
     * The plan behind "Re-run this mutant" for [row] of [list]. [coveringTests] are the tests the report links to
     * the mutant; [unsaved] says whether its file has edits not yet on disk. Disabled while a run is in progress.
     */
    fun rerun(row: SurvivorRow, list: SurvivorList, coveringTests: List<RelatedTest>, unsaved: Boolean, exists: (String) -> Boolean): RerunPlan {
        if (isRunning()) return RerunPlan.Disabled(RUN_IN_PROGRESS)
        val paths = ReportPaths(workspaceRoot, view.reportRoot)
        val named = coveringTests.map { workspaceRoot.relativize(paths.resolve(it.file)).joinToString("/") }
        val tests = SurvivorActions.rerunTests(row, named, list.entry)
        // The rerun's baseline tolerates the tests the run found flaky, as the run's own did.
        val flaky = ExplorerBadges.flaky(list.warnings, list.flakyNames)?.names.orEmpty()
        return SurvivorActions.rerunPlan(row, tests, RerunCapabilities.of(adapter), unsaved, flaky, exists)
    }

    companion object {
        const val RUN_IN_PROGRESS = "A run is already in progress in this workspace"

        /** Why Run is disabled for [state]; null when Run is available. */
        fun disabledReason(state: RunState): String? = when {
            !state.selected -> "Select a folder or file to run"
            state.running -> RUN_IN_PROGRESS
            state.relatedTests == 0 -> "The selection has no related tests; add a test that covers it, then Refresh"
            state.keptTests == 0 -> "Tick at least one related test to run"
            else -> null
        }
    }
}
