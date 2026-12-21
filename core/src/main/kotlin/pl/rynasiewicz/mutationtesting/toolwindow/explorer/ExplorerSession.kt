package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.controller.SetupProblem
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.MarkerDescription
import pl.rynasiewicz.mutationtesting.config.markerDescription
import pl.rynasiewicz.mutationtesting.console.RerunCapabilities
import pl.rynasiewicz.mutationtesting.controller.StaleReason
import pl.rynasiewicz.mutationtesting.config.LocatedError
import pl.rynasiewicz.mutationtesting.config.MutationConfig
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings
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

    companion object {
        /** Before the first load: no config problem is claimed, nothing is listed, and [firstRun] is [FirstRunView.Loaded.NONE]. */
        fun empty(projectRoot: Path) = ExplorerSession(true, emptyList(), null, null, null, emptyList(), projectRoot)
    }

    fun workspace(name: String): Workspace? = config?.workspaces.orEmpty().firstOrNull { it.name == name }

    fun adapterOf(name: String): Adapter? = workspace(name)?.adapter

    /** The workspace's directory; the project root itself when the workspace sits there. */
    fun workspaceRoot(name: String): Path = RunRequest.workspaceRoot(projectRoot, workspace(name) ?: error("No workspace named $name"))

    /** The directory of every configured workspace, in config order. */
    fun workspaceRoots(): List<Path> = config?.workspaces.orEmpty().map { RunRequest.workspaceRoot(projectRoot, it) }

    /** The same load with each workspace's dismissed "tests changed" keys taken from [dismissed]; nothing is re-read. */
    fun withDismissed(dismissed: (String) -> Set<String>): ExplorerSession =
        ExplorerSession(trusted, errors, versionRefusal, updateNotice, config, listed.map { it.copy(dismissed = dismissed(it.name)) }, projectRoot)

    // Queries: pure over this snapshot and the selection passed in; none touches the file system.

    /** What the actions can do for the selected file or folder; null when none is selected. */
    fun selection(q: ExplorerQuery): ExplorerSelection? {
        val pick = q.pick as? ExplorerPick.Target ?: return null
        val view = view(pick.workspace) ?: return null
        return ExplorerSelection(pick.workspace, workspaceRoot(pick.workspace), adapterOf(pick.workspace), view, pick.node, q.unticked) { q.isRunning(pick.workspace) }
    }

    /** The Run settings of the selection, or null when nothing is selected or no test would run. */
    fun runSettings(q: ExplorerQuery): RunSettings? = selection(q)?.run()

    /** Why Run (and every action built on it) is disabled; null when it is available. */
    fun runReason(q: ExplorerQuery): String? {
        if (q.setupProblem != null) return SetupProblem.FIX_FIRST
        val selection = selection(q) ?: return ExplorerSelection.disabledReason(ExplorerSelection.RunState(selected = false, relatedTests = 0, keptTests = 0))
        return selection.runDisabledReason
    }

    /** Why the survivors pane's Run link is disabled, or null when it is enabled: Run's own reason, else that no target would run. */
    fun runLinkReason(q: ExplorerQuery): String? = runReason(q) ?: if (runSettings(q) == null) "No runnable target is selected" else null

    private fun capabilities(q: ExplorerQuery): Set<Capability> =
        (q.pick as? ExplorerPick.Target)?.let { adapterOf(it.workspace)?.capabilities.orEmpty().toSet() }.orEmpty()

    /** The ignore-marker comment style of the selected workspace's adapter. */
    fun marker(q: ExplorerQuery): MarkerDescription =
        (q.pick as? ExplorerPick.Target)?.let { adapterOf(it.workspace)?.markerDescription() } ?: IgnoreMarker.DEFAULT

    /** The "Audit Ignores" button's plan for the selection. */
    fun auditPlan(q: ExplorerQuery): AuditRun.Plan = if (q.setupProblem != null) AuditRun.plan(null, SetupProblem.FIX_FIRST, emptySet()) else selection(q)?.audit() ?: AuditRun.plan(null, runReason(q), emptySet())

    /** One plan behind both "Run Survivors" entries; [exists] says whether a survivor's workspace file is on disk. */
    fun survivorRunPlan(q: ExplorerQuery, exists: (String) -> Boolean): SurvivorRun.Plan =
        if (q.setupProblem != null) SurvivorRun.plan(q.survivors, SetupProblem.FIX_FIRST, false, RerunCapabilities.of(null), null) else selection(q)?.survivorRun(q.survivors, exists)
            ?: SurvivorRun.plan(q.survivors, runReason(q), false, RerunCapabilities.of(null), null)

    /**
     * What "Re-run this mutant" does for [row]: the run to launch, or the refusal to show. [unsaved] says whether the row's
     * file has edits not yet on disk and [exists] whether a workspace-relative file is still there; the panel supplies both.
     */
    fun rerun(q: ExplorerQuery, row: SurvivorRow, unsaved: Boolean, exists: (String) -> Boolean): ExplorerRerunLaunch {
        val pick = q.pick as? ExplorerPick.Target ?: return ExplorerRerunLaunch.NotSelected
        if (q.setupProblem != null) return ExplorerRerunLaunch.Refused("Cannot re-run this mutant: ${SetupProblem.FIX_FIRST}")
        val selection = selection(q) ?: return ExplorerRerunLaunch.NotSelected
        val plan = selection.rerun(row, q.survivors, q.actionState.survivorTests(row), unsaved, exists)
        val settings = plan.settings(RunSettings(workspace = pick.workspace))
            ?: return ExplorerRerunLaunch.Refused("Cannot re-run this mutant: ${plan.disabledReason}")
        return ExplorerRerunLaunch.Launch(settings)
    }

    /**
     * The survivors and audit pane of [path] in [workspace], read from the loaded history. Reads report files, so call it
     * on a pooled thread; [isFile] says whether a path is a regular file. An unreadable report is a note, never an
     * exception, except where [isCancellation] says the failure is the host cancelling the read.
     */
    fun survivorsFor(workspace: String, path: String, isFile: (Path) -> Boolean, isCancellation: (Exception) -> Boolean = { false }): SurvivorsRead {
        val view = view(workspace) ?: return SurvivorsRead(SurvivorList(null, null, null, emptyList()), null)
        val list = runCatching { ExplorerSurvivors.rows(view.history, path, view.reportRoot) }
            .getOrElse { logWarning("Could not read the run report for $path", it); SurvivorList(null, null, ExplorerSurvivors.UNREADABLE, emptyList()) }
        val reports = runCatching { workspaceRoot(workspace).resolve(workspace(workspace)!!.storage!!.reports!!) }.getOrNull()
        val audit = try {
            AuditPane.forPath(view.history, path, view.reportRoot, { e -> reports?.resolve(e.report)?.let(isFile) == true })
        } catch (e: Exception) {
            if (isCancellation(e)) throw e
            logWarning("Could not build the audit pane for $path", e)
            AuditPane.unreadable()
        }
        return SurvivorsRead(list, audit)
    }

    /** What the Survivors pane shows for [q] (its [ExplorerQuery.survivors] is the list shown) and the loaded [audit] pane. */
    fun survivorsPane(q: ExplorerQuery, audit: AuditPane.Model?): SurvivorsPane {
        val selected = q.pick is ExplorerPick.Target
        val list = q.survivors
        return SurvivorsPane(
            empty = ExplorerSurvivors.emptyText(selected, list, runLinkReason(q)),
            header = if (selected) SurvivorActions.title(list) else "Survivors",
            headerTooltip = list.entry?.takeIf { selected }?.let(ExplorerSurvivors::runTooltip),
            auditLines = audit?.let { listOfNotNull(it.summary) + it.rows + listOfNotNull(it.moreText, it.note) },
        )
    }

    /** The banner over the survivors list: the run's warnings, its flaky tests and the update notice; null when none. */
    fun banner(list: SurvivorList, warningsExpanded: Boolean, flakyExpanded: Boolean): SurvivorBanner? {
        val flaky = ExplorerBadges.flaky(list.warnings, list.flakyNames)
        return SurvivorBanner.of(flaky?.rest ?: list.warnings, updateNotice, warningsExpanded, flaky, flakyExpanded)
    }

    /**
     * Whether "Ignore..." can write a marker for [row] into a file whose current text is [documentText]: the refusal to show,
     * or the marker style and filter the reason dialog needs. Asked before the dialog so a typed reason is never lost.
     */
    fun ignore(q: ExplorerQuery, row: SurvivorRow, documentText: String): ExplorerIgnoreCheck {
        val marker = marker(q)
        val filter = IgnoreMarker.filterFor(marker, row)
        val unavailable = IgnoreMarker.unavailableReason(row, marker)
        IgnoreMarker.precheck(documentText, row.ignoreTarget.line, row.lineText, filter, marker, unavailable)?.let {
            return ExplorerIgnoreCheck.Refused("${row.file}:${row.ignoreTarget.line}: $it.")
        }
        return ExplorerIgnoreCheck.Ask(marker, filter, unavailable)
    }

    /** One run of every file that needs one, below the selected file, folder or workspace; null when nothing does. */
    fun staleSettings(q: ExplorerQuery): RunSettings? = if (q.setupProblem != null) null else when (val pick = q.pick) {
        is ExplorerPick.Root -> ExplorerRunSettings.staleSettings(pick.workspace, pick.nodes)
        is ExplorerPick.Target -> ExplorerRunSettings.staleSettings(pick.workspace, listOf(pick.node))
        ExplorerPick.None -> null
    }

    /** Whether [action] is shown and enabled for [q], and the text for its tooltip. */
    fun availability(action: ExplorerAction, q: ExplorerQuery): Availability {
        val node = (q.pick as? ExplorerPick.Target)?.node
        val row = q.survivorRow
        fun enabled(on: Boolean) = Availability(true, on, null)
        return when (action) {
            ExplorerAction.RUN, ExplorerAction.RUN_SINCE -> runReason(q).let { Availability(true, it == null && runSettings(q) != null, it) }
            ExplorerAction.RUN_OUTDATED -> Availability(true, staleSettings(q) != null, q.setupProblem?.let { SetupProblem.FIX_FIRST })
            ExplorerAction.AUDIT_IGNORES -> auditPlan(q).let { Availability(AuditRun.offered(capabilities(q)), it.settings != null, it.disabledReason ?: AuditRun.DESCRIPTION) }
            ExplorerAction.RUN_SURVIVORS -> survivorRunPlan(q, q.actionState::fileExists).let { Availability(true, it.settings != null, it.description) }
            ExplorerAction.IGNORE -> {
                val visible = IgnoreMarker.visible(row, capabilities(q))
                val reason = if (visible && row != null) IgnoreMarker.unavailableReason(row, marker(q)) else null
                Availability(visible, visible && reason == null, reason)
            }
            ExplorerAction.RERUN_MUTANT -> SurvivorActions.rerunOffered(row).let { Availability(it, it && q.setupProblem == null, q.setupProblem?.let { SetupProblem.FIX_FIRST }) }
            ExplorerAction.OPEN_SOURCE, ExplorerAction.COPY_PROMPT -> enabled(true)
            ExplorerAction.COPY_PROMPT_TREE -> enabled(node != null)
            ExplorerAction.OPEN_TEST -> enabled(node != null && (node.tests.isNotEmpty() || node.staleness.reason != StaleReason.NO_RUN))
            ExplorerAction.PER_TEST_VIEW, ExplorerAction.OPEN_LAST_REPORT -> enabled(q.actionState.canOpenLastReport)
            ExplorerAction.DISMISS -> enabled(node != null && TestsChangedDismissal.keys(node).isNotEmpty())
            ExplorerAction.SURVIVOR_JUMP_TO_SOURCE, ExplorerAction.SHOW_DIFF -> enabled(row != null)
            ExplorerAction.SURVIVOR_OPEN_TEST -> enabled(q.actionState.survivorTests(row).isNotEmpty())
        }
    }
}

/** The outcome of [ExplorerSession.rerun]. */
sealed interface ExplorerRerunLaunch {
    data class Launch(val settings: RunSettings) : ExplorerRerunLaunch
    /** [message] is the whole balloon text. */
    data class Refused(val message: String) : ExplorerRerunLaunch
    data object NotSelected : ExplorerRerunLaunch
}

/** The Survivors pane's data for one target: the list and the audit pane, or null before any audit run. */
data class SurvivorsRead(val list: SurvivorList, val audit: AuditPane.Model?)

/** A read that could not finish; the Explorer shows a note and the cause goes to the log, which the IDE routes to idea.log. */
private fun logWarning(message: String, cause: Throwable) {
    java.util.logging.Logger.getLogger(ExplorerSession::class.java.name).log(java.util.logging.Level.WARNING, message, cause)
}

/** What the Survivors pane renders; [auditLines] is null while there is no audit pane to show. */
data class SurvivorsPane(val empty: EmptyText, val header: String, val headerTooltip: String?, val auditLines: List<String>?)

/** The outcome of [ExplorerSession.ignore]. [Refused.message] is the whole balloon text. */
sealed interface ExplorerIgnoreCheck {
    /** [unavailable] is [IgnoreMarker.unavailableReason], which the write command checks again against the live document. */
    data class Ask(val marker: MarkerDescription, val filter: String?, val unavailable: String?) : ExplorerIgnoreCheck
    data class Refused(val message: String) : ExplorerIgnoreCheck
}
