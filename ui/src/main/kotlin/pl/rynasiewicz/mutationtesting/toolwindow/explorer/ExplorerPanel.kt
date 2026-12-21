package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.markerDescription
import pl.rynasiewicz.mutationtesting.MutationTerms
import com.intellij.icons.AllIcons
import pl.rynasiewicz.mutationtesting.report.ScoreLevel
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.CheckBoxList
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.treeStructure.Tree
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.ConfigTarget
import pl.rynasiewicz.mutationtesting.config.MutationConfig
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.config.isTrustedForMutationRuns
import pl.rynasiewicz.mutationtesting.config.navigatable
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.console.ProjectDescribeCache
import pl.rynasiewicz.mutationtesting.controller.Fingerprint
import pl.rynasiewicz.mutationtesting.controller.Watch
import pl.rynasiewicz.mutationtesting.protocol.ProtocolSchema
import pl.rynasiewicz.mutationtesting.history.AttemptStore
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.history
import pl.rynasiewicz.mutationtesting.runconfig.MutationRuns
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.JavaProcessLauncher
import pl.rynasiewicz.mutationtesting.runconfig.NoLock
import pl.rynasiewicz.mutationtesting.controller.RunContext
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest
import pl.rynasiewicz.mutationtesting.runconfig.WorkspaceDiscovery
import pl.rynasiewicz.mutationtesting.wizard.AdapterDescriptors
import pl.rynasiewicz.mutationtesting.controller.AdapterStamp
import pl.rynasiewicz.mutationtesting.wizard.AdapterUpdates
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.PopupHandler
import java.awt.event.MouseEvent
import com.intellij.ui.SearchTextField
import java.awt.BorderLayout
import javax.swing.event.DocumentEvent
import java.awt.datatransfer.StringSelection
import java.nio.file.Files
import java.nio.file.Path
import com.intellij.openapi.ui.popup.JBPopupFactory
import pl.rynasiewicz.mutationtesting.console.RelatedTests
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel

class ExplorerToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = ExplorerPanel(project)
        Disposer.register(toolWindow.disposable, panel)
        toolWindow.contentManager.addContent(ContentFactory.getInstance().createContent(panel, "", false))
        panel.reload()
    }

    companion object {
        const val ID = "Mutation Explorer"
    }
}

/** Swing glue over [ExplorerModel]: the target tree, the selected target's related tests, and the toolbar. */
class ExplorerPanel(private val project: Project) : SimpleToolWindowPanel(true, true), Disposable {
    private val root: Path get() = Path.of(project.basePath!!)
    private val state = ExplorerState { load() }
    private val tree = Tree(DefaultTreeModel(DefaultMutableTreeNode()))
    private val tests = CheckBoxList<String>()
    private val note = JBLabel().apply { foreground = com.intellij.util.ui.JBUI.CurrentTheme.ContextHelp.FOREGROUND; border = com.intellij.util.ui.JBUI.Borders.empty(GAP_S, GAP_L, GAP_M, GAP_L) }
    private val testsHeader = header("Related tests", AllIcons.RunConfigurations.Junit)
    private val targetsHeader = header("Targets", AllIcons.Nodes.Folder)
    private val search = SearchTextField(false)
    private var all: List<ExplorerRoot> = emptyList()

    /** The standing setup problems by workspace name, from `describe` or a run that hit one; they block every run in that workspace. */
    private val setupProblems: Map<String, pl.rynasiewicz.mutationtesting.controller.SetupProblem>
        get() = project.service<ProjectDescribeCache>().cache.setupProblems()

    /** The red setup banner, over the whole window; the yellow warnings stay in [bannerHost]. */
    private val setupBannerHost = JPanel(BorderLayout()).apply { isVisible = false }
    /** Workspaces whose Re-check is running, and those whose last Re-check found the problem still standing. */
    private val rechecking = mutableSetOf<String>()
    private val stillBroken = mutableSetOf<String>()
    private var setupChecked: List<String>? = null
    private var needsAttention = false
    private val sortByStatus = ExplorerSort.Preference(
        { key, default -> com.intellij.ide.util.PropertiesComponent.getInstance(project).getBoolean(key, default) },
        { key, value -> com.intellij.ide.util.PropertiesComponent.getInstance(project).setValue(key, value, false) },
    )
    private var loading = true
    /** Centred spinner over the tree while a load runs; it appears after a short delay so fast loads never flash it. */
    private val treeLoading = com.intellij.ui.components.JBLoadingPanel(BorderLayout(), this)
    private var hoveredRow = -1
    private val survivors = object : com.intellij.ui.components.JBList<SurvivorRow>() {
        override fun getToolTipText(event: MouseEvent): String? =
            locationToIndex(event.point).takeIf { it >= 0 && getCellBounds(it, it)?.contains(event.point) == true }
                ?.let { "<html>" + com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(model.getElementAt(it).tooltip).replace("\n", "<br>") + "</html>" }
    }
    private val survivorsHeader = header("Survivors", AllIcons.RunConfigurations.TestFailed)
    /** The audit block: a collapsible group whose open state outlives refreshes within a session; it opens again on the next IDE start. */
    private val auditHost = JPanel(BorderLayout()).apply { isVisible = false }
    private val auditResults = JBLabel("", AllIcons.General.InspectionsEye, javax.swing.SwingConstants.LEFT).apply { isVisible = false }
    /** Run warnings and the adapter-update notice, one banner above the survivors list ([SurvivorBanner]). */
    private val bannerHost = JPanel(BorderLayout()).apply { isVisible = false }
    private var warningsExpanded = false
    private var flakyExpanded = false
    /** Everything one load found, replaced as a whole so a render never mixes two loads. */
    @Volatile private var session = ExplorerSession.empty(root)

    /** The newest load, built on a pooled thread; [session] adopts it on the EDT together with the tree, so no query sees one load's session with another's nodes. */
    @Volatile private var loadedSession: ExplorerSession? = null
    private var survivorGeneration = 0
    private var survivorList = SurvivorList(null, null, ExplorerSurvivors.NO_RUN, emptyList())
    private val actionState = ExplorerActionStateCache()
    /** Every wizard entry point of this panel opens the wizard through this one launcher. */
    private val wizard = ExplorerRerun.Launcher(
        confirm = { Messages.showYesNoDialog(project, it.message, it.title, Messages.getQuestionIcon()) == Messages.YES },
    ) { pl.rynasiewicz.mutationtesting.wizard.ui.WizardDialog.show(project) }

    init {
        tree.isRootVisible = false
        tree.emptyText.text = ExplorerModel.LOADING_TEXT
        tree.emptyText.appendSecondaryText(ExplorerModel.LOADING_HINT, com.intellij.ui.SimpleTextAttributes.GRAYED_ATTRIBUTES, null)
        treeLoading.setLoadingText(ExplorerModel.LOADING_TEXT)
        treeLoading.startLoading()
        tree.addComponentListener(object : java.awt.event.ComponentAdapter() {
            override fun componentResized(e: java.awt.event.ComponentEvent) { if (!loading && tree.rowCount == 0) show(all) }
        })
        tree.cellRenderer = Renderer { hoveredRow }
        installHoverDismiss()
        javax.swing.ToolTipManager.sharedInstance().registerComponent(tree)
        tree.addTreeSelectionListener { if (!restoringFolds) showTests() }
        tree.addTreeExpansionListener(object : javax.swing.event.TreeExpansionListener {
            override fun treeExpanded(e: javax.swing.event.TreeExpansionEvent) = remember(e, true)
            override fun treeCollapsed(e: javax.swing.event.TreeExpansionEvent) = remember(e, false)
            private fun remember(e: javax.swing.event.TreeExpansionEvent, expanded: Boolean) {
                if (restoringFolds) return
                val key = (e.path.lastPathComponent as? DefaultMutableTreeNode)?.let(::foldKey) ?: return
                if (!folding.initialized) {
                    // First user fold: seed with the default (roots expanded) so other roots keep their state.
                    (tree.model.root as? DefaultMutableTreeNode)?.children()?.toList()?.forEach { n ->
                        (n as? DefaultMutableTreeNode)?.let(::foldKey)?.let { folding.set(it, tree.isExpanded(javax.swing.tree.TreePath(n.path))) }
                    }
                }
                folding.set(key, expanded)
            }
        })
        tests.emptyText.text = "Select a target above to see its related tests"
        tests.setCheckBoxListListener { _, _ -> updateTestsHeader() }
        val testsPane = JPanel(BorderLayout()).apply {
            add(JPanel(BorderLayout()).apply { add(testsHeader, BorderLayout.NORTH); add(note, BorderLayout.CENTER) }, BorderLayout.NORTH)
            add(JBScrollPane(tests).apply { border = com.intellij.util.ui.JBUI.Borders.empty() }, BorderLayout.CENTER)
        }
        survivors.cellRenderer = SurvivorRenderer()
        auditHost.add(pl.rynasiewicz.mutationtesting.Collapsible.of("Ignore audit", auditResults, expandedByDefault = true, persistKey = pl.rynasiewicz.mutationtesting.Collapsible.AUDIT_KEY), BorderLayout.CENTER)
        val survivorsPane = JPanel(BorderLayout()).apply {
            add(JPanel(BorderLayout()).apply { add(survivorsHeader, BorderLayout.NORTH); add(bannerHost, BorderLayout.CENTER) }, BorderLayout.NORTH)
            add(JBScrollPane(survivors).apply { border = com.intellij.util.ui.JBUI.Borders.empty() }, BorderLayout.CENTER)
            add(auditHost, BorderLayout.SOUTH)
        }
        // Related tests pane disabled by the global ExplorerPreferences: it stays built (its list still holds the
        // selection, all ticked), it is just not shown.
        val right: JComponent = if (ExplorerPreferences.showRelatedTests) {
            com.intellij.ui.OnePixelSplitter(true, SURVIVORS_SHARE).apply { firstComponent = testsPane; secondComponent = survivorsPane }
        } else {
            survivorsPane
        }
        search.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = show(all)
        })
        val left = JPanel(BorderLayout()).apply {
            add(
                JPanel(BorderLayout()).apply {
                    add(
                        JPanel(BorderLayout()).apply {
                            add(targetsHeader, BorderLayout.CENTER)
                            add(legendHelp(), BorderLayout.EAST)
                        },
                        BorderLayout.CENTER,
                    )
                    add(search, BorderLayout.SOUTH)
                },
                BorderLayout.NORTH,
            )
            treeLoading.add(JBScrollPane(tree).apply { border = com.intellij.util.ui.JBUI.Borders.empty() }, BorderLayout.CENTER)
            add(treeLoading, BorderLayout.CENTER)
        }
        setContent(JPanel(BorderLayout()).apply {
            add(setupBannerHost, BorderLayout.NORTH)
            add(com.intellij.ui.OnePixelSplitter(true, TREE_SHARE).apply { firstComponent = left; secondComponent = right }, BorderLayout.CENTER)
        })
        val group = DefaultActionGroup(
            object : DumbAwareAction("Run", ExplorerLaunch.description("Run"), AllIcons.Actions.Execute) {
                override fun actionPerformed(e: AnActionEvent) = run()
                override fun update(e: AnActionEvent) = present(e, ExplorerAction.RUN, ExplorerLaunch.description("Run"))
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
            },
            object : DumbAwareAction(ExplorerActions.RUN_SINCE, ExplorerLaunch.description(ExplorerActions.RUN_SINCE), ExplorerActions.spec(ExplorerActions.RUN_SINCE).icon) {
                override fun actionPerformed(e: AnActionEvent) {
                    val run = runSettings() ?: return
                    val dialog = DiffBaseDialog(project, root, DiffBaseChoices.load(project, root))
                    if (!dialog.showAndGet()) return
                    val base = dialog.chosen ?: return
                    DiffBaseChoices.remember(project, base)
                    ExplorerLaunch.launch(project, ExplorerActions.sinceSettings(run, base) ?: return)
                }
                override fun update(e: AnActionEvent) = present(e, ExplorerAction.RUN_SINCE, ExplorerLaunch.description(ExplorerActions.RUN_SINCE))
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
            },
            toolbarAction(ExplorerActions.RUN_OUTDATED, ExplorerActions.spec(ExplorerActions.RUN_OUTDATED).icon, enabled = { available(ExplorerAction.RUN_OUTDATED).enabled }) { ExplorerLaunch.launch(project, staleSettings() ?: return@toolbarAction) },
            object : DumbAwareAction(AuditRun.TEXT, AuditRun.DESCRIPTION, AllIcons.General.InspectionsEye) {
                override fun actionPerformed(e: AnActionEvent) {
                    ExplorerLaunch.launch(project, auditPlan().settings ?: return)
                }
                override fun update(e: AnActionEvent) = present(e, ExplorerAction.AUDIT_IGNORES)
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
            },
            toolbarAction("Copy as Prompt", AllIcons.Actions.Copy, enabled = { available(ExplorerAction.COPY_PROMPT).enabled }) { copyPrompt() },
            object : com.intellij.openapi.actionSystem.ToggleAction("Needs Attention", ExplorerLaunch.description("Needs Attention"), AllIcons.General.Filter), DumbAware {
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
                override fun isSelected(e: AnActionEvent) = needsAttention
                override fun setSelected(e: AnActionEvent, state: Boolean) {
                    needsAttention = state
                    show(all)
                }
            },
            object : com.intellij.openapi.actionSystem.ToggleAction("Sort by Status", ExplorerLaunch.description("Sort by Status"), AllIcons.ObjectBrowser.Sorted), DumbAware {
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
                override fun isSelected(e: AnActionEvent) = sortByStatus.enabled
                override fun setSelected(e: AnActionEvent, state: Boolean) {
                    sortByStatus.enabled = state
                    show(all)
                }
            },
            toolbarAction("Refresh", AllIcons.Actions.Refresh) { reload() },
            gearMenu(),
        )
        val runSurvivors = object : DumbAwareAction(SurvivorRun.TEXT, null, ExplorerActions.spec(SurvivorRun.TEXT).icon) {
            override fun actionPerformed(e: AnActionEvent) {
                ExplorerLaunch.launch(project, survivorRunPlan(live = true).settings ?: return)
            }
            override fun update(e: AnActionEvent) = present(e, ExplorerAction.RUN_SURVIVORS)
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
        }
        PopupHandler.installPopupMenu(
            tree,
            DefaultActionGroup(
                action(MutationTerms.JUMP_TO_SOURCE, AllIcons.Actions.EditSource, enabled = { available(ExplorerAction.OPEN_SOURCE).enabled }) { openSource() },
                runSurvivors,
                action("Copy as Prompt", AllIcons.Actions.Copy, enabled = { available(ExplorerAction.COPY_PROMPT_TREE).enabled }) { copyPrompt() },
                eventAction("Open Test", AllIcons.RunConfigurations.Junit, enabled = { available(ExplorerAction.OPEN_TEST).enabled }) { openTestFor(it) },
                eventAction("Per-Test View", AllIcons.Actions.ListFiles, enabled = { available(ExplorerAction.PER_TEST_VIEW).enabled }) { perTestView(it) },
                action("Open Last Report", AllIcons.Actions.ListFiles, enabled = { available(ExplorerAction.OPEN_LAST_REPORT).enabled }) { openLastReport() },
                action(
                    ExplorerActions.DISMISS, ExplorerActions.spec(ExplorerActions.DISMISS).icon,
                    enabled = { available(ExplorerAction.DISMISS).enabled },
                    description = "Hide the warning for the tests as they are now; it returns on their next change",
                ) { dismissTestsChanged() },
            ),
            PLACE,
        )
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean {
                val index = tests.locationToIndex(event.point).takeIf { it >= 0 } ?: return false
                return openTest(tests.getItemAt(index) ?: return false)
            }
        }.installOn(tests)
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean {
                val index = survivors.locationToIndex(event.point).takeIf { it >= 0 } ?: return false
                survivors.selectedIndex = index
                return openSurvivor(survivors.model.getElementAt(index))
            }
        }.installOn(survivors)
        PopupHandler.installPopupMenu(
            survivors,
            DefaultActionGroup(
                action(MutationTerms.JUMP_TO_SOURCE, AllIcons.Actions.EditSource, enabled = { available(ExplorerAction.SURVIVOR_JUMP_TO_SOURCE).enabled }) {
                    survivors.selectedValue?.let(::openSurvivor)
                },
                eventAction("Open Test", AllIcons.RunConfigurations.Junit, enabled = { available(ExplorerAction.SURVIVOR_OPEN_TEST).enabled }) { openSurvivorTest(it) },
                action("Show Diff", AllIcons.Actions.Diff, enabled = { available(ExplorerAction.SHOW_DIFF).enabled }) { showDiff() },
                action("Copy as Prompt", AllIcons.Actions.Copy, enabled = { available(ExplorerAction.COPY_PROMPT).enabled }) { copyPrompt() },
                object : DumbAwareAction("Ignore…", IGNORE_DESCRIPTION, AllIcons.RunConfigurations.TestIgnored) {
                    override fun actionPerformed(e: AnActionEvent) { survivors.selectedValue?.let(::ignoreSurvivor) }
                    override fun update(e: AnActionEvent) = present(e, ExplorerAction.IGNORE, IGNORE_DESCRIPTION)
                    override fun getActionUpdateThread() = ActionUpdateThread.EDT
                },
                object : DumbAwareAction(ExplorerActions.RERUN_MUTANT, "Rerun only this mutant against the tests that covered it", ExplorerActions.spec(ExplorerActions.RERUN_MUTANT).icon) {
                    override fun actionPerformed(e: AnActionEvent) { survivors.selectedValue?.let(::rerunMutant) }
                    override fun update(e: AnActionEvent) = present(e, ExplorerAction.RERUN_MUTANT)
                    override fun getActionUpdateThread() = ActionUpdateThread.EDT
                },
                runSurvivors,
            ),
            SURVIVORS_PLACE,
        )
        val rightGroup = DefaultActionGroup()
        val manager = ActionManager.getInstance()
        toolbar = JPanel(BorderLayout()).apply {
            add(manager.createActionToolbar(PLACE, group, true).also { it.targetComponent = this@ExplorerPanel }.component, BorderLayout.CENTER)
            add(manager.createActionToolbar(PLACE, rightGroup, true).also { it.targetComponent = this@ExplorerPanel }.component, BorderLayout.EAST)
        }
        state.onChange {
            ApplicationManager.getApplication().invokeLater {
                val next = loadedSession ?: return@invokeLater
                session = next
                show(next.roots)
            }
        }
        state.connect(project, this)
        project.messageBus.connect(this)
            .subscribe(pl.rynasiewicz.mutationtesting.console.MutantRerunListener.TOPIC, pl.rynasiewicz.mutationtesting.console.MutantRerunListener { _, id, status ->
                ApplicationManager.getApplication().invokeLater {
                    publishSurvivors(selected(), SurvivorActions.afterRerun(survivorList, id, status), null)
                }
            })
        project.messageBus.connect(this)
            .subscribe(pl.rynasiewicz.mutationtesting.console.SetupProblemListener.TOPIC, pl.rynasiewicz.mutationtesting.console.SetupProblemListener {
                ApplicationManager.getApplication().invokeLater { showBanner(); refreshActionState(selected()) }
            })
        project.messageBus.connect(this)
            .subscribe(pl.rynasiewicz.mutationtesting.console.SetupVerifiedListener.TOPIC, pl.rynasiewicz.mutationtesting.console.SetupVerifiedListener { reload() })
        ApplicationManager.getApplication().messageBus.connect(this)
            .subscribe(com.intellij.ide.trustedProjects.TrustedProjectsListener.TOPIC, TrustPrompt.trustListener(project) { reload() })
        state.connectFiles(project, this, project.service<ProjectHashCache>().cache) { refresh ->
            ApplicationManager.getApplication().executeOnPooledThread(refresh)
        }
    }

    /** Refreshes in the background, showing the tree's busy indicator until [show] receives the result. */
    fun reload() {
        ApplicationManager.getApplication().invokeLater { loading = true; treeLoading.startLoading() }
        ApplicationManager.getApplication().executeOnPooledThread { state.refresh() }
    }

    private fun load(): List<ExplorerRoot> {
        val result = ConfigLoader.load(root, emptyList())
        val config = result.config
        val versionRefusal = if (result.errors.isEmpty()) null else FirstRunView.versionRefusal(root.resolve(ConfigFiles.COMMITTED))
        val notice = config?.let { c ->
            AdapterUpdates.check(c.workspaces.orEmpty().map { RunRequest.workspaceRoot(root, it) }, AdapterDescriptors.bundled())
        }
        val trusted = project.isTrustedForMutationRuns()
        val views = if (config != null && FirstRunView.listsTargets(trusted, hasConfig = true)) loadViews(config) else emptyList()
        val next = ExplorerSession(trusted, result.errors, versionRefusal, notice, config, views, root)
        loadedSession = next
        return next.roots
    }

    /** One view per workspace: the reads of history, attempts, hashes and discovery that need the disk. */
    private fun loadViews(config: MutationConfig): List<WorkspaceView> {
        val slots = project.service<MutationRuns>().slots
        val describeCache = project.service<ProjectDescribeCache>().cache
        val hashes = project.service<ProjectHashCache>().cache
        return config.workspaces.orEmpty().map { workspace ->
            val wsRoot = RunRequest.workspaceRoot(root, workspace)
            val described = describeCache.peek(workspace, wsRoot)?.keys.orEmpty()
            WorkspaceView(
                workspace.name!!,
                WorkspaceDiscovery.of(slots, workspace, wsRoot),
                history(workspace).asRunHistory(),
                Watch.fingerprint(wsRoot, workspace.watch.orEmpty(), hashes),
                slots.isRunning(workspace.name!!),
                workspace.results!!.thresholds!!,
                workspace.adapter?.reportRoot,
                { Watch.hashFiles(wsRoot, it, hashes) },
                AttemptStore(wsRoot.resolve(workspace.storage!!.reports!!), workspace.name!!).load(),
                Fingerprint.of(workspace, root, described, ProtocolSchema.protocolVersion, Os.current(), wsRoot).keys,
                Watch.fingerprint(wsRoot, workspace.tests?.manifests.orEmpty(), hashes),
                WorkspaceDiscovery.deps(slots, workspace, wsRoot),
                dismissed(workspace.name!!),
            )
        }
    }

    /** This workspace's dismissed "tests changed" keys, stored per project as `workspace|key`. */
    private fun dismissed(workspace: String): Set<String> = dismissedStore.forWorkspace(workspace)

    private val dismissedStore = DismissedStore(
        { com.intellij.ide.util.PropertiesComponent.getInstance(project).getList(DismissedStore.KEY).orEmpty() },
        { com.intellij.ide.util.PropertiesComponent.getInstance(project).setList(DismissedStore.KEY, it) },
    )

    /** Shows a Dismiss link on the hovered tests-changed row and handles a click on it. */
    private fun installHoverDismiss() {
        tree.addMouseMotionListener(object : java.awt.event.MouseMotionAdapter() {
            override fun mouseMoved(e: MouseEvent) = hover(rowAt(e))
        })
        tree.addMouseListener(object : java.awt.event.MouseAdapter() {
            override fun mouseExited(e: MouseEvent) = hover(-1)
            override fun mouseClicked(e: MouseEvent) {
                val row = rowAt(e).takeIf { it >= 0 && it == hoveredRow } ?: return
                val path = tree.getPathForRow(row) ?: return
                val item = (path.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? Selected ?: return
                val bounds = tree.getRowBounds(row) ?: return
                val cell = tree.cellRenderer.getTreeCellRendererComponent(tree, path.lastPathComponent, false, false, true, row, false) as? ColoredTreeCellRenderer ?: return
                if (cell.getFragmentTagAt(e.x - bounds.x) == DISMISS_TAG) dismiss(item)
            }
        })
    }

    /** The row under the pointer by height alone, so the Dismiss link past the label's text still counts as on the row. */
    private fun rowAt(e: MouseEvent): Int {
        val row = tree.getClosestRowForLocation(e.x, e.y)
        val bounds = if (row >= 0) tree.getRowBounds(row) else null
        return if (bounds != null && e.y >= bounds.y && e.y < bounds.y + bounds.height) row else -1
    }

    private fun hover(row: Int) {
        if (row == hoveredRow) return
        val old = hoveredRow
        hoveredRow = row
        tree.treeDidChange() // row widths change with the Dismiss link; drop cached sizes
        listOf(old, row).filter { it >= 0 }.forEach { r -> tree.getRowBounds(r)?.let { b -> tree.repaint(0, b.y, tree.width, b.height) } }
    }

    private fun dismissTestsChanged() {
        dismiss(selected() ?: return)
    }

    private fun dismiss(selected: Selected) {
        val keys = ExplorerActions.dismissEntries(selected.workspace, selected.target)
        if (keys.isEmpty()) return
        dismissedStore.add(keys)
        redisplayDismissed()
    }

    /** Re-badges the loaded views with the stored dismissals; the dismissed set is the only input that changed, so nothing is re-read from disk. */
    private fun redisplayDismissed() {
        session = session.withDismissed(::dismissed)
        show(session.roots)
    }

    private fun history(workspace: Workspace): HistoryStore = workspace.history(root)

    private fun show(roots: List<ExplorerRoot>) {
        all = roots
        val names = roots.map { it.workspace }
        if (names != setupChecked) { setupChecked = names; preflight() }
        showBanner()
        if (loading) { loading = false; treeLoading.stopLoading() }
        val query = search.text
        val filtered = ExplorerModel.filter(if (needsAttention) ExplorerBadges.needsAttention(roots) else roots, query)
        val shown = if (sortByStatus.enabled) filtered.map { it.copy(nodes = ExplorerSort.byStatus(it.nodes)) } else filtered
        tree.emptyText.text = ExplorerModel.emptyText(query) ?: com.intellij.util.ui.StatusText.getDefaultEmptyText()
        val setup = FirstRunView.of(
            FirstRunView.Inputs(root, session.firstRun, roots.isEmpty(), query.isNotBlank()),
        )
        if (setup != null) {
            val maxChars = (tree.visibleRect.width - 2 * com.intellij.util.ui.JBUI.scale(EMPTY_TEXT_INSET))
                .div(tree.getFontMetrics(tree.font).charWidth('m').coerceAtLeast(1)).coerceAtLeast(MIN_WRAP_CHARS)
            val lines = FirstRunView.wrap(setup.text, maxChars)
            tree.emptyText.text = lines.firstOrNull().orEmpty()
            lines.drop(1).forEach { tree.emptyText.appendLine(it) }
            setup.links.forEachIndexed { i, link ->
                if (i > 0) tree.emptyText.appendSecondaryText("  ", SimpleTextAttributes.REGULAR_ATTRIBUTES, null)
                tree.emptyText.appendSecondaryText(link.text, SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { follow(link.target) }
            }
        }
        val selectedKey = (tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.let(::foldKey)
        val top = DefaultMutableTreeNode()
        shown.forEach { r -> top.add(DefaultMutableTreeNode(r).also { node -> add(node, r.workspace, r.nodes) }) }
        restoringFolds = true
        try {
            tree.model = DefaultTreeModel(top)
            restoreFolds(top, selectedKey)
        } finally {
            restoringFolds = false
        }
        showTests()
    }

    private val folding get() = project.service<ExplorerFolding>()
    private var restoringFolds = false

    private fun foldKey(node: DefaultMutableTreeNode): String? = when (val o = node.userObject) {
        is ExplorerRoot -> ExplorerFolding.rootKey(o.workspace)
        is Selected -> ExplorerFolding.nodeKey(o.workspace, o.target.path)
        else -> null
    }

    /** Re-expands the remembered nodes (parents first) and re-selects [selectedKey] in the rebuilt tree. */
    private fun restoreFolds(top: DefaultMutableTreeNode, selectedKey: String?) {
        val folds = folding
        val searching = search.text.isNotBlank()
        val nodes = top.preorderEnumeration().toList().filterIsInstance<DefaultMutableTreeNode>().drop(1)
        nodes.forEach { node ->
            val key = foldKey(node) ?: return@forEach
            // While searching, unfold everything so matches are visible (not persisted: restoringFolds guards the listener).
            val expand = searching || if (folds.initialized) folds.isExpanded(key) else node.userObject is ExplorerRoot
            if (expand && !node.isLeaf) tree.expandPath(javax.swing.tree.TreePath(node.path))
        }
        if (selectedKey != null) nodes.firstOrNull { foldKey(it) == selectedKey }?.let { tree.selectionPath = javax.swing.tree.TreePath(it.path) }
    }

    private fun add(parent: DefaultMutableTreeNode, workspace: String, nodes: List<ExplorerNode>): Unit = nodes.forEach { item ->
        parent.add(DefaultMutableTreeNode(Selected(workspace, item)).also { if (item is ExplorerFolder) add(it, workspace, item.children) })
    }

    private data class Selected(val workspace: String, val target: ExplorerNode)

    private fun selected(): Selected? = (tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject as? Selected

    private fun showTests() {
        tests.clear()
        val selected = selected()
        note.text = selected?.target?.testsNote.orEmpty()
        selected?.target?.tests?.forEach { tests.addItem(it.path, it.label, true) }
        note.isVisible = note.text.isNotEmpty()
        updateTestsHeader()
        showSurvivors(selected)
    }

    /**
     * Fills the Survivors pane from the run the selected entry's score comes from. The report is
     * read on a pooled thread; a result for an older selection is dropped.
     */
    private fun showSurvivors(selected: Selected?) {
        val generation = ++survivorGeneration
        if (selected == null || session.view(selected.workspace) == null) {
            publishSurvivors(selected, SurvivorList(null, null, null, emptyList()), null)
            return
        }
        val path = selected.target.path
        val loaded = session
        ApplicationManager.getApplication().executeOnPooledThread {
            val read = loaded.survivorsFor(selected.workspace, path, { Files.isRegularFile(it) }) { it is com.intellij.openapi.progress.ProcessCanceledException }
            ApplicationManager.getApplication().invokeLater {
                if (generation == survivorGeneration && !project.isDisposed) publishSurvivors(selected, read.list, read.audit)
            }
        }
    }

    private fun publishSurvivors(selected: Selected?, list: SurvivorList, audit: AuditPane.Model?) {
        survivorList = list
        survivors.setListData(list.rows.toTypedArray())
        val pane = session.survivorsPane(query(), audit)
        survivors.emptyText.text = pane.empty.text
        when (pane.empty.runLink) {
            RunLink.NONE -> Unit
            RunLink.ENABLED -> survivors.emptyText.appendText(" ").appendText("Run", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { run() }
            RunLink.DISABLED -> survivors.emptyText.appendText(" Run (${pane.empty.runDisabledReason})", SimpleTextAttributes.GRAYED_ATTRIBUTES)
        }
        survivorsHeader.text = pane.header
        survivorsHeader.toolTipText = pane.headerTooltip
        val auditLines = pane.auditLines
        auditHost.isVisible = auditLines != null
        auditResults.isVisible = auditLines != null
        auditResults.text = auditLines?.joinToString("<br>", "<html>", "</html>") { com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(it) }.orEmpty()
        showBanner()
        refreshActionState(selected)
    }

    private fun showBanner() {
        bannerHost.removeAll()
        val model = session.banner(survivorList, warningsExpanded, flakyExpanded)
        val problems = setupProblems
        val needsWizard = ExplorerModel.needsWizard(all, problems)
        val banners = ExplorerModel.setupBanners(all, problems)
        bannerHost.isVisible = model != null || needsWizard
        // Setup errors (red, blocking) sit over the whole window, one per broken workspace, apart from the yellow warnings below.
        setupBannerHost.removeAll()
        setupBannerHost.isVisible = banners.isNotEmpty()
        setupBannerHost.layout = javax.swing.BoxLayout(setupBannerHost, javax.swing.BoxLayout.Y_AXIS)
        banners.forEach { (name, problem) -> setupBannerHost.add(setupBanner(name, problem, named = all.size > 1)) }
        setupBannerHost.revalidate()
        setupBannerHost.repaint()
        val stack = JPanel().apply { layout = javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS) }
        if (model == null && needsWizard) {
            val banner = com.intellij.ui.InlineBanner(com.intellij.ui.EditorNotificationPanel.Status.Error)
            banner.showCloseButton(false)
            banner.setMessage(ExplorerModel.SETUP_PROBLEM_TEXT)
            banner.addAction(MutationTerms.RERUN_WIZARD) { rerunWizard(forUpdate = false) }
            stack.add(banner)
        }
        if (model != null) {
            val esc = com.intellij.openapi.util.text.StringUtil::escapeXmlEntities
            val banner = com.intellij.ui.InlineBanner(com.intellij.ui.EditorNotificationPanel.Status.Warning)
            banner.showCloseButton(false)
            banner.setMessage((listOfNotNull(model.updateNotice, model.flakyLine) + model.flakyDetails + listOfNotNull(model.summary) + model.details).joinToString("<br>", "<html>", "</html>") { esc(it) })
            if (model.updateNotice != null) banner.addAction("Update") { rerunWizard(forUpdate = true) }
            model.flakyToggle?.let { verb ->
                banner.addAction(verb) { flakyExpanded = !flakyExpanded; showBanner() }
            }
            model.toggle?.let { verb ->
                banner.addAction(verb) { warningsExpanded = !warningsExpanded; showBanner() }
            }
            stack.add(banner)
        }
        bannerHost.add(stack, BorderLayout.CENTER)
        bannerHost.revalidate()
        bannerHost.repaint()
    }

    /** The red, blocking banner of one workspace's setup problem: the message, a copyable fix, Re-check and Show Details... */
    private fun setupBanner(workspaceName: String, problem: pl.rynasiewicz.mutationtesting.controller.SetupProblem, named: Boolean): com.intellij.ui.InlineBanner {
        val esc = com.intellij.openapi.util.text.StringUtil::escapeXmlEntities
        val banner = com.intellij.ui.InlineBanner(com.intellij.ui.EditorNotificationPanel.Status.Error)
        banner.showCloseButton(false)
        val checking = workspaceName in rechecking
        val status = when {
            checking -> pl.rynasiewicz.mutationtesting.controller.SetupProblem.CHECKING
            workspaceName in stillBroken -> pl.rynasiewicz.mutationtesting.controller.SetupProblem.stillBroken(problem.missing)
            else -> null
        }
        val dir = if (named) session.workspace(workspaceName)?.root?.takeIf { it != "." }?.let { "$it/" } else null
        banner.setMessage(problem.bannerLines(workspaceName.takeIf { named }, dir, status).joinToString("<br>", "<html>", "</html>") { esc(it) })
        problem.fix.forEach { fix ->
            banner.addAction("Copy command") {
                com.intellij.openapi.ide.CopyPasteManager.getInstance().setContents(java.awt.datatransfer.StringSelection(fix.command))
            }
        }
        if (!checking) banner.addAction("Re-check") { preflight(force = true, only = workspaceName) }
        banner.addAction("Show Details...") { SetupProblemDetailsDialog(project, workspaceName, problem).show() }
        return banner
    }

    /**
     * Asks the adapters to `describe` themselves on a pooled thread and publishes the setup problems they report.
     * [force] ("Re-check") forgets the cached description first, [only] limits it to one workspace. One check per workspace
     * at a time; nothing runs in an untrusted project.
     */
    fun preflight(force: Boolean = false, only: String? = null) {
        if (!project.isTrustedForMutationRuns()) return
        val workspaces = all.filter { only == null || it.workspace == only }.mapNotNull { session.workspace(it.workspace) }
            .filter { it.adapter?.describe != null && rechecking.add(it.name!!) }
        if (workspaces.isEmpty()) return
        if (force) workspaces.forEach { stillBroken.remove(it.name!!) }
        showBanner()
        ApplicationManager.getApplication().executeOnPooledThread {
            val cache = project.service<ProjectDescribeCache>().cache
            val runner = CommandRunner(JavaProcessLauncher(), project.service<MutationRuns>().slots, NoLock)
            val still = mutableSetOf<String>()
            try {
                workspaces.forEach { ws ->
                    val wsRoot = RunRequest.workspaceRoot(root, ws)
                    val describe = { w: pl.rynasiewicz.mutationtesting.config.Workspace -> runner.describe(w, RunContext(wsRoot, emptyMap(), System::getenv), pl.rynasiewicz.mutationtesting.runconfig.Silent) }
                    val problem = if (force) cache.recheck(ws, wsRoot, describe) else cache.get(ws, wsRoot, describe).setup
                    if (force && problem != null) still += ws.name!!
                }
            } finally {
                ApplicationManager.getApplication().invokeLater({
                    workspaces.forEach { rechecking.remove(it.name!!) }
                    stillBroken += still
                    showBanner()
                    refreshActionState(selected())
                }, project.disposed)
            }
        }
    }

    /**
     * Recomputes the context actions' [ExplorerActionState] on a pooled thread and publishes it on
     * the EDT; a result from an older selection is dropped by the cache's generation check.
     */
    private fun refreshActionState(selected: Selected?) {
        val gen = actionState.begin()
        if (selected == null) return
        val view = session.view(selected.workspace) ?: return
        val rows = survivorList.rows
        val entry = survivorList.entry
        val wsRoot = runCatching { wsRoot(selected.workspace) }.getOrNull() ?: return
        val reports = runCatching { wsRoot.resolve(workspace(selected.workspace).storage!!.reports!!) }.getOrNull()
        val paths = pl.rynasiewicz.mutationtesting.report.ReportPaths(wsRoot, view.reportRoot)
        ApplicationManager.getApplication().executeOnPooledThread {
            val run by lazy { entry?.let { SurvivorActions.run(view.history.report(it), it.sampled) } }
            val result = ExplorerActionState.compute(
                lastReport = { reports?.let { ExplorerLastReport.of(view.history, selected.target.path, view.reportRoot, it, selected.workspace) } },
                exists = { Files.isRegularFile(it) },
                rows = rows,
                fileExists = { Files.exists(wsRoot.resolve(it)) },
            ) { row ->
                val reconciled = run ?: return@compute emptyList()
                SurvivorActions.tests(reconciled, row) { file -> runCatching { Files.isRegularFile(paths.resolve(file)) }.getOrDefault(false) }
            }
            ApplicationManager.getApplication().invokeLater { actionState.publish(gen, result) }
        }
    }

    /** Refuses early when the marker cannot be written, asks for a reason, inserts the marker as one undoable edit. */
    private fun ignoreSurvivor(row: SurvivorRow) {
        val selected = selected() ?: return
        val file = com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByNioFile(wsRoot(selected.workspace).resolve(row.file))
        val document = file?.let { com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().getDocument(it) }
            ?: return refusal("${row.file} no longer exists.")
        val check = session.ignore(query(), row, document.text)
        val ask = when (check) {
            is ExplorerIgnoreCheck.Ask -> check
            is ExplorerIgnoreCheck.Refused -> return refusal(check.message)
        }
        val marker = ask.marker
        val filter = ask.filter
        val dialog = IgnoreReasonDialog(project, row.text, row.ignoreTarget.line, filter, marker)
        if (!dialog.showAndGet()) return
        val reason = dialog.reason
        // Asked outside the write command: VCS may check the file out (and show its own dialog) to make it writable.
        val status = com.intellij.openapi.vfs.ReadonlyStatusHandler.getInstance(project).ensureFilesWritable(listOf(file))
        if (status.hasReadonlyFiles()) {
            // The platform has already told the user why (its dialog, or the VCS); it cannot tell a cancel from a refusal.
            return
        }
        val markerDocument = object : IgnoreMarker.MarkerDocument {
            override val text: String get() = document.text
            override val writable: Boolean get() = document.isWritable
            override fun insert(offset: Int, text: String) = document.insertString(offset, text)
        }
        // The line check and the insert share one write command, so the document cannot change between them.
        val result = com.intellij.openapi.command.WriteCommandAction.writeCommandAction(project).withName("Ignore Mutant")
            .compute<IgnoreMarker.Applied, RuntimeException> {
                IgnoreMarker.apply(markerDocument, row.ignoreTarget.line, row.lineText, filter, reason, marker, ask.unavailable)
            }
        when (result) {
            is IgnoreMarker.Applied.Refused -> refusal("${row.file}: ${result.message}.")
            is IgnoreMarker.Applied.Inserted -> com.intellij.openapi.fileEditor.OpenFileDescriptor(project, file, result.offset).navigate(true)
        }
    }

    /** A non-modal balloon in the plugin's notification group; the user's work is untouched. */
    private fun refusal(message: String) {
        com.intellij.notification.NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATION_GROUP)
            ?.createNotification("Mutant not ignored", message, com.intellij.notification.NotificationType.WARNING)
            ?.notify(project)
    }

    private fun openSurvivor(row: SurvivorRow): Boolean {
        val selected = selected() ?: return false
        val opened = ExplorerNavigation.openMutant(project, wsRoot(selected.workspace), session.view(selected.workspace)?.reportRoot, row)
        if (!opened) {
            com.intellij.notification.NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATION_GROUP)
                ?.createNotification("Cannot open ${row.file}:${row.line}:${row.column}: the file is gone or shorter than the run saw", com.intellij.notification.NotificationType.WARNING)
                ?.notify(project)
        }
        return opened
    }

    private fun showDiff() {
        val row = survivors.selectedValue ?: return
        val selected = selected() ?: return
        val file = wsRoot(selected.workspace).resolve(row.file)
        val diff = runCatching { SurvivorActions.diff(row, com.intellij.openapi.vfs.LocalFileSystem.getInstance().findFileByNioFile(file)
            ?.let { com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().getDocument(it)?.text } ?: java.nio.file.Files.readString(file)) }
            .getOrDefault(pl.rynasiewicz.mutationtesting.decoration.MutantDiff.SourceChanged)
        val text = when (diff) {
            is pl.rynasiewicz.mutationtesting.decoration.MutantDiff.Changed -> diff.text()
            pl.rynasiewicz.mutationtesting.decoration.MutantDiff.SourceChanged -> pl.rynasiewicz.mutationtesting.decoration.MutantDiff.SourceChanged.TEXT
        }
        val area = javax.swing.JTextArea(text).apply { isEditable = false; font = com.intellij.openapi.editor.colors.EditorColorsManager.getInstance().globalScheme.getFont(com.intellij.openapi.editor.colors.EditorFontType.PLAIN); border = javax.swing.BorderFactory.createEmptyBorder(8, 8, 8, 8) }
        JBPopupFactory.getInstance().createComponentPopupBuilder(com.intellij.ui.components.JBScrollPane(area), area)
            .setTitle("${row.file}:${row.line} ${row.mutator}").setResizable(true).setMovable(true).setRequestFocus(true)
            .createPopup().showInBestPositionFor(com.intellij.openapi.actionSystem.impl.SimpleDataContext.getProjectContext(project))
    }

    private fun rerunMutant(row: SurvivorRow) {
        val selected = selected() ?: return
        val workspaceRoot = wsRoot(selected.workspace)
        val unsaved = com.intellij.openapi.vfs.LocalFileSystem.getInstance().findFileByNioFile(workspaceRoot.resolve(row.file))
            ?.let { com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().isFileModified(it) } == true
        when (val launch = session.rerun(query(), row, unsaved) { file -> java.nio.file.Files.exists(workspaceRoot.resolve(file)) }) {
            is ExplorerRerunLaunch.Launch -> ExplorerLaunch.launch(project, launch.settings)
            is ExplorerRerunLaunch.Refused -> com.intellij.notification.NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATION_GROUP)
                ?.createNotification(launch.message, com.intellij.notification.NotificationType.WARNING)
                ?.notify(project)
            ExplorerRerunLaunch.NotSelected -> Unit
        }
    }

    private fun openSurvivorTest(e: AnActionEvent) {
        val selected = selected() ?: return
        val view = session.view(selected.workspace) ?: return
        val paths = pl.rynasiewicz.mutationtesting.report.ReportPaths(wsRoot(selected.workspace), view.reportRoot)
        val tests = actionState.state.survivorTests(survivors.selectedValue)
        val open = { t: pl.rynasiewicz.mutationtesting.console.RelatedTest -> pl.rynasiewicz.mutationtesting.console.OpenRelatedTestAction.open(project, paths, t) }
        when (tests.size) {
            0 -> Unit
            1 -> open(tests.single())
            else -> JBPopupFactory.getInstance().createPopupChooserBuilder(tests)
                .setTitle("Open Test")
                .setRenderer(com.intellij.ui.dsl.listCellRenderer.textListCellRenderer { pl.rynasiewicz.mutationtesting.console.OpenRelatedTestAction.label(it) })
                .setItemChosenCallback { open(it) }
                .createPopup().showInBestPositionFor(e.dataContext)
        }
    }

    private fun updateTestsHeader() {
        val target = selected()?.target
        testsHeader.text = if (target == null) "Related tests" else {
            val total = tests.itemsCount
            val ticked = total - unticked().size
            val muted = com.intellij.ui.ColorUtil.toHtmlColor(com.intellij.util.ui.JBUI.CurrentTheme.ContextHelp.FOREGROUND)
            "<html><b>Related tests</b> &nbsp;<font color='$muted'>for</font> <b>${target.name}</b> &nbsp;<font color='$muted'>$ticked of $total selected</font></html>"
        }
    }

    /** The help icon beside the Targets header; hovering it lists every status ([ExplorerLegend]). */
    private fun legendHelp() = JBLabel(AllIcons.General.ContextHelp).apply {
        border = com.intellij.util.ui.JBUI.Borders.empty(0, 4)
        toolTipText = ExplorerLegend.html()
    }

    private fun header(title: String, icon: javax.swing.Icon) = JBLabel(title, icon, javax.swing.SwingConstants.LEFT).apply {
        font = com.intellij.util.ui.JBFont.label().asBold()
        isOpaque = true
        background = com.intellij.util.ui.JBUI.CurrentTheme.ToolWindow.headerBackground()
        border = javax.swing.BorderFactory.createCompoundBorder(
            com.intellij.ui.SideBorder(JBColor.border(), com.intellij.ui.SideBorder.TOP or com.intellij.ui.SideBorder.BOTTOM),
            com.intellij.util.ui.JBUI.Borders.empty(GAP_M, GAP_L),
        )
    }

    private fun unticked(): Set<String> = (0 until tests.itemsCount).mapNotNull { i -> tests.getItemAt(i)?.takeUnless { tests.isItemSelected(it) } }.toSet()

    private fun workspace(name: String) = session.workspace(name) ?: throw NoSuchElementException(name)

    /** The adapter of the named workspace, looked up from the loaded config. */
    private fun adapterOf(workspace: String) = session.adapterOf(workspace)

    /** The selection the session's queries are asked about; the panel owns it, the session does not hold it. */
    private fun query() = ExplorerQuery(pick(), unticked(), survivorList, survivors.selectedValue, actionState.state, (pick() as? ExplorerPick.Root)?.let { setupProblems[it.workspace] } ?: (pick() as? ExplorerPick.Target)?.let { setupProblems[it.workspace] }) { project.service<MutationRuns>().slots.isRunning(it) }

    private fun pick(): ExplorerPick = when (val item = (tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject) {
        is ExplorerRoot -> ExplorerPick.Root(item.workspace, item.nodes)
        is Selected -> ExplorerPick.Target(item.workspace, item.target)
        else -> ExplorerPick.None
    }

    private fun available(action: ExplorerAction) = session.availability(action, query())

    /** Shows the session's answer for [action]; [fallback] is the tooltip when the answer gives none. */
    private fun present(e: AnActionEvent, action: ExplorerAction, fallback: String? = null) {
        val answer = available(action)
        e.presentation.isVisible = answer.visible
        e.presentation.isEnabled = answer.enabled
        (answer.description ?: fallback)?.let { e.presentation.description = it }
    }

    private fun selection(): ExplorerSelection? = session.selection(query())

    private fun runSettings() = session.runSettings(query())

    private fun auditPlan() = session.auditPlan(query())

    /** [live] checks the disk, as the click must; the enablement check reads the pooled job's cached answer instead. */
    private fun survivorRunPlan(live: Boolean): SurvivorRun.Plan {
        val q = query()
        val pick = q.pick as? ExplorerPick.Target
        if (!live || pick == null) return session.survivorRunPlan(q, q.actionState::fileExists)
        val workspaceRoot = wsRoot(pick.workspace)
        return session.survivorRunPlan(q) { Files.exists(workspaceRoot.resolve(it)) }
    }

    private fun staleSettings() = session.staleSettings(query())

    private fun run() {
        ExplorerLaunch.launch(project, runSettings() ?: return)
    }

    private fun wsRoot(name: String) = RunRequest.workspaceRoot(root, workspace(name))

    private fun openSource() {
        val selected = selected() ?: return
        ExplorerNavigation.open(project, wsRoot(selected.workspace), selected.target.path)
    }

    private fun openLastReport() {
        val selected = selected() ?: return
        val last = actionState.state.lastReport ?: return
        val workspace = workspace(selected.workspace)
        pl.rynasiewicz.mutationtesting.console.OpenReportAction.open(project, last.file, workspace, wsRoot(selected.workspace)) {
            pl.rynasiewicz.mutationtesting.console.OpenReportAction.show(project, last.name, it)
        }
    }

    private fun openTest(path: String): Boolean {
        val selected = selected() ?: return false
        val line = openable(selected).firstOrNull { it.path == path }?.line
        return ExplorerNavigation.open(project, wsRoot(selected.workspace), path, line)
    }

    /** The selected entry's related tests with their lines: the last report covering it first, a text scan otherwise. */
    private fun openable(selected: Selected): List<OpenableTest> {
        val view = session.view(selected.workspace)
        val wsRoot = wsRoot(selected.workspace)
        val path = selected.target.path
        val report = view?.let { v ->
            TargetRuns.of(v.history, path, v.reportRoot).shown
                ?.let { runCatching { RelatedTests.forTarget(v.history.report(it), path, v.reportRoot) }.getOrNull() }
        }.orEmpty()
        return ExplorerTestLines.resolve(path, selected.target.tests.map { it.path }, report) { file ->
            runCatching { Files.readString(wsRoot.resolve(file)) }.getOrNull()
        }
    }

    private fun openTestFor(e: AnActionEvent) {
        val selected = selected() ?: return
        val tests = openable(selected)
        val wsRoot = wsRoot(selected.workspace)
        when (tests.size) {
            0 -> Unit
            1 -> ExplorerNavigation.open(project, wsRoot, tests.single().path, tests.single().line)
            else -> JBPopupFactory.getInstance().createPopupChooserBuilder(tests)
                .setTitle("Open Test")
                .setRenderer(com.intellij.ui.dsl.listCellRenderer.textListCellRenderer { t -> "${t.path}:${t.line}" + if (t.kills > 0) "  (killed ${t.kills})" else "" })
                .setItemChosenCallback { ExplorerNavigation.open(project, wsRoot, it.path, it.line) }
                .createPopup().showInBestPositionFor(e.dataContext)
        }
    }

    /** Tests of the last scored run by kills; a row opens its test file. Unavailable cases are a balloon, not a one-row popup. */
    private fun perTestView(e: AnActionEvent) {
        val selected = selected() ?: return
        val view = session.view(selected.workspace) ?: return
        val path = selected.target.path
        val workspace = selected.workspace
        // The report is read and parsed off the EDT; the popup or balloon is shown back on it.
        ApplicationManager.getApplication().executeOnPooledThread {
            val shown = TargetRuns.of(view.history, path, view.reportRoot).shown
            val result = if (shown == null) PerTestView.Unavailable(ExplorerPerTest.NO_RUN)
            else runCatching { view.history.report(shown) }.fold(
                { ExplorerPerTest.forTarget(it, path, view.reportRoot, workspace) },
                { PerTestView.Unavailable(ExplorerPerTest.UNREADABLE) },
            )
            ApplicationManager.getApplication().invokeLater({ showPerTest(e, selected, path, result) }, { project.isDisposed })
        }
    }

    private fun showPerTest(e: AnActionEvent, selected: Selected, path: String, result: PerTestView) {
        when (result) {
            is PerTestView.Unavailable -> com.intellij.notification.NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATION_GROUP)
                ?.createNotification("Per-Test View", result.reason + ".", com.intellij.notification.NotificationType.INFORMATION)?.notify(project)
            is PerTestView.Entries -> {
                val wsRoot = wsRoot(selected.workspace)
                val rows = result.items
                com.intellij.openapi.ui.popup.JBPopupFactory.getInstance().createPopupChooserBuilder(rows)
                    .setTitle(ExplorerPerTest.title(path))
                    .setAdText(path)
                    .setRenderer(com.intellij.ui.dsl.listCellRenderer.textListCellRenderer { it.text })
                    .setItemChosenCallback { item -> item.file?.let { ExplorerNavigation.open(project, wsRoot, it, 1) } }
                    .createPopup().showInBestPositionFor(e.dataContext)
            }
        }
    }

    private fun copyPrompt() {
        val selected = selected() ?: return
        val workspace = workspace(selected.workspace)
        val wsRoot = RunRequest.workspaceRoot(root, workspace)
        val ticked = selected.target.tests.map { it.path } - unticked()
        try {
            val text = withDefaultPrompt(root, workspace) { ExplorerPrompt.text(it, selected.target.path, ticked, history(it), wsRoot) }
            CopyPasteManager.getInstance().setContents(StringSelection(text))
            ExplorerLaunch.notifyPromptCopied(project)
        } catch (e: Exception) {
            showPromptFailure(project, root, ExplorerPrompt.failure(e, LOG::warn), COPY_TITLE)
        }
    }

    override fun dispose() = Unit

    /** What a link of the empty state does. */
    private fun follow(target: FirstRunView.Target) {
        when (target) {
            FirstRunView.Target.Trust -> if (TrustPrompt.confirmAndGrantTrust(project)) reload()
            is FirstRunView.Target.Browse -> com.intellij.ide.BrowserUtil.browse(target.url)
            FirstRunView.Target.Wizard -> if (wizard.setUp(java.nio.file.Files.isRegularFile(root.resolve(ConfigFiles.COMMITTED)))) reload()
            is FirstRunView.Target.OpenConfig -> target.location.navigatable(project)?.navigate(true)
            FirstRunView.Target.CheckUpdates -> com.intellij.openapi.options.ShowSettingsUtil.getInstance().showSettingsDialog(project, "Plugins")
            FirstRunView.Target.ShowRunOutput -> com.intellij.openapi.wm.ToolWindowManager.getInstance(project).getToolWindow("Run")?.activate(null)
            FirstRunView.Target.CheckSetup -> openCheckSetup()
            FirstRunView.Target.Run -> run()
        }
    }

    /** Runs the setup check off the EDT and shows its result. */
    private fun openCheckSetup() {
        val trusted = project.isTrustedForMutationRuns()
        ApplicationManager.getApplication().executeOnPooledThread {
            val descriptors = AdapterDescriptors.bundled()
            val workspaceRoots = session.workspaceRoots()
            val found = workspaceRoots.firstNotNullOfOrNull { wsRoot ->
                descriptors.firstOrNull { AdapterStamp.read(wsRoot, it.adapter) is AdapterStamp.Read.Found }?.let { it to wsRoot }
            }
            val report = found?.let { (d, wsRoot) -> pl.rynasiewicz.mutationtesting.wizard.SetupCheck.run(d.id, wsRoot, trusted) }
            ApplicationManager.getApplication().invokeLater { SetupCheckDialog.show(project, report) }
        }
    }

    /** Asks first: the wizard rewrites the mutation config files. */
    private fun rerunWizard(forUpdate: Boolean) {
        if (wizard.rerun(forUpdate)) reload()
    }

    /** The gear dropdown: [ExplorerActions.gear], in that order. */
    private fun gearMenu(): DefaultActionGroup {
        val behaviour = mapOf<String, () -> Unit>(
            ExplorerActions.SETTINGS to {
                com.intellij.openapi.options.ShowSettingsUtil.getInstance().showSettingsDialog(project, pl.rynasiewicz.mutationtesting.config.ConfigOverviewConfigurable::class.java)
            },
            MutationTerms.RERUN_WIZARD to { rerunWizard(forUpdate = false) },
            ExplorerActions.CHECK_SETUP to { openCheckSetup() },
            ExplorerActions.RESTORE_DISMISSED to { dismissedStore.clear(); redisplayDismissed() },
        )
        val group = DefaultActionGroup(
            ExplorerActions.gear.mapNotNull { text ->
                behaviour[text]?.let { toolbarAction(text, ExplorerActions.spec(text).icon, enabled = { text != ExplorerActions.RESTORE_DISMISSED || !dismissedStore.isEmpty() }, perform = it) }
            },
        )
        group.isPopup = true
        group.templatePresentation.icon = AllIcons.General.GearPlain
        group.templatePresentation.text = "More actions"
        return group
    }

    private fun toolbarAction(text: String, icon: javax.swing.Icon, enabled: () -> Boolean = { true }, perform: () -> Unit) =
        action(text, icon, enabled, ExplorerLaunch.description(text), perform)

    private fun action(text: String, icon: javax.swing.Icon, enabled: () -> Boolean = { true }, description: String? = null, perform: () -> Unit) = object : DumbAwareAction(text, description, icon) {
        override fun actionPerformed(e: AnActionEvent) = perform()
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = enabled()
        }
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
    }

    private fun eventAction(text: String, icon: javax.swing.Icon, enabled: () -> Boolean, perform: (AnActionEvent) -> Unit) = object : DumbAwareAction(text, null, icon) {
        override fun actionPerformed(e: AnActionEvent) = perform(e)
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = enabled()
        }
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
    }

    private class SurvivorRenderer : com.intellij.ui.ColoredListCellRenderer<SurvivorRow>() {
        override fun customizeCellRenderer(list: javax.swing.JList<out SurvivorRow>, value: SurvivorRow?, index: Int, selected: Boolean, hasFocus: Boolean) {
            value ?: return
            icon = when (value.icon) {
                SurvivorIcon.NOT_REACHED -> AllIcons.RunConfigurations.TestIgnored
                SurvivorIcon.SURVIVED -> AllIcons.RunConfigurations.TestFailed
            }
            append(value.file.substringAfterLast('/') + "  ", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            append(value.text)
        }
    }

    private class Renderer(private val hovered: () -> Int) : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean) {
            when (val item = (value as? DefaultMutableTreeNode)?.userObject) {
                is ExplorerRoot -> {
                    append(item.workspace, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                    item.problems.forEach { append("  $it", SimpleTextAttributes.ERROR_ATTRIBUTES) }
                    if (item.nodes.isEmpty() && item.problems.isEmpty()) append("  ${ExplorerModel.NO_TARGETS_TEXT}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }
                is Selected -> {
                    val label = RowLabel.of(item.target)
                    val statusIcon = when (label.icon) {
                        StatusIcon.TEST_UNKNOWN -> AllIcons.RunConfigurations.TestUnknown
                        StatusIcon.TEST_NOT_RAN -> AllIcons.RunConfigurations.TestNotRan
                        StatusIcon.INFORMATION -> AllIcons.General.Information
                        StatusIcon.WARNING -> AllIcons.General.Warning
                        StatusIcon.SCORE -> AllIcons.RunConfigurations.TestPassed
                    }
                    icon = if (label.folder) folderIcon(statusIcon, label.icon, label.folderCheck) else statusIcon
                    append(item.target.name, if (label.bold) SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES else SimpleTextAttributes.REGULAR_ATTRIBUTES)
                    toolTipText = "<html>" + com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(label.tooltip).replace("\n", "<br>") + "</html>"
                    if (label.score.isNotEmpty()) append("  ${label.score}", SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, themeColour(StatusStyle.scoreColor(label.scoreLevel, label.approximate))))
                    label.badge?.let { badge ->
                        val colour = label.badgeTone?.let(StatusStyle::badgeColor)
                        append("  $badge", if (colour == null) SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES else SimpleTextAttributes(SimpleTextAttributes.STYLE_ITALIC, themeColour(colour)))
                    }
                    label.note?.let { append("  $it", SimpleTextAttributes.GRAYED_ATTRIBUTES) }
                    if (row == hovered() && label.dismissable) append("  Dismiss", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES, DISMISS_TAG)
                }
            }
        }

        /** The folder icon with the status icon as a small bottom-right overlay; a folder with nothing to flag stays plain. */
        private fun folderIcon(status: javax.swing.Icon, kind: StatusIcon, check: ScoreLevel?): javax.swing.Icon {
            if (kind == StatusIcon.SCORE) {
                val level = check ?: return AllIcons.Nodes.Folder
                return checks.getOrPut(level) {
                    val check = if (level == ScoreLevel.HIGH) PassedBadge else com.intellij.util.IconUtil.scale(AllIcons.General.Warning, null, OVERLAY_SCALE)
                    com.intellij.ui.LayeredIcon(2).apply {
                        setIcon(AllIcons.Nodes.Folder, 0)
                        setIcon(check, 1, javax.swing.SwingConstants.SOUTH_EAST)
                    }
                }
            }
            return overlays.getOrPut(kind) {
                com.intellij.ui.LayeredIcon(2).apply {
                    setIcon(AllIcons.Nodes.Folder, 0)
                    setIcon(com.intellij.util.IconUtil.scale(status, null, OVERLAY_SCALE), 1, javax.swing.SwingConstants.SOUTH_EAST)
                }
            }
        }

        private val overlays = HashMap<StatusIcon, javax.swing.Icon>()
        private val checks = HashMap<ScoreLevel, javax.swing.Icon>()

        private fun themeColour(colour: ThemeColor): JBColor = JBColor.namedColor(colour.key, JBColor(colour.light, colour.dark))
    }

    private companion object {
        const val IGNORE_DESCRIPTION = "Add an ignore marker above this mutant so later runs skip it"
        const val PLACE = "MutationExplorer"
        const val DISMISS_TAG = "dismiss"
        const val SURVIVORS_PLACE = "MutationExplorerSurvivors"
        const val NOTIFICATION_GROUP = MutationTerms.NOTIFICATION_GROUP_ID
        const val COPY_TITLE = "Copy as Prompt"
        private val LOG = com.intellij.openapi.diagnostic.Logger.getInstance(ExplorerPanel::class.java)
        const val OVERLAY_SCALE = 0.6f
        const val GAP_S = 2
        const val GAP_M = 4
        const val GAP_L = 8
        const val TREE_SHARE = 0.6f
        const val SURVIVORS_SHARE = 0.5f
        /** Horizontal inset of the tree's empty text on each side, before scaling. */
        const val EMPTY_TEXT_INSET = 16
        /** Narrowest wrap width for the setup text, in characters. */
        const val MIN_WRAP_CHARS = 20
    }
}

/** A solid green disc with a bold white tick: stays readable as a folder overlay on any folder colour. */
private object PassedBadge : javax.swing.Icon {
    private const val SIZE = 11
    override fun getIconWidth() = com.intellij.util.ui.JBUI.scale(SIZE)
    override fun getIconHeight() = com.intellij.util.ui.JBUI.scale(SIZE)
    override fun paintIcon(c: java.awt.Component?, g: java.awt.Graphics, x: Int, y: Int) {
        val g2 = g.create() as java.awt.Graphics2D
        try {
            g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(java.awt.RenderingHints.KEY_STROKE_CONTROL, java.awt.RenderingHints.VALUE_STROKE_PURE)
            val w = iconWidth.toFloat()
            g2.color = java.awt.Color(0x1B, 0x7F, 0x37)
            g2.fill(java.awt.geom.Ellipse2D.Float(x.toFloat(), y.toFloat(), w, w))
            g2.color = java.awt.Color.WHITE
            g2.stroke = java.awt.BasicStroke(w * 0.17f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND)
            val path = java.awt.geom.Path2D.Float()
            path.moveTo(x + w * 0.25, y + w * 0.53)
            path.lineTo(x + w * 0.43, y + w * 0.71)
            path.lineTo(x + w * 0.76, y + w * 0.31)
            g2.draw(path)
        } finally {
            g2.dispose()
        }
    }
}

/**
 * Builds a prompt with [build]. When the workspace has no template, the default is added to the
 * committed config and used for this build; a config that cannot be written fails with the reason.
 */
internal fun withDefaultPrompt(projectRoot: java.nio.file.Path, workspace: pl.rynasiewicz.mutationtesting.config.Workspace, build: (pl.rynasiewicz.mutationtesting.config.Workspace) -> String): String =
    try {
        build(workspace)
    } catch (_: PromptTemplateMissing) {
        DefaultPrompt.write(projectRoot, workspace.name)?.let { throw pl.rynasiewicz.mutationtesting.controller.PromptException(it) }
        build(workspace.copy(prompts = mapOf(DefaultPrompt.NAME to DefaultPrompt.TEMPLATE)))
    }

/** Shows [failure]; when it offers "Open Config", that button opens the committed mutation config. */
internal fun showPromptFailure(project: Project, projectRoot: java.nio.file.Path, failure: PromptFailure, title: String) {
    if (!failure.offerOpenConfig) return Messages.showErrorDialog(project, failure.message, title)
    val answer = Messages.showYesNoDialog(project, failure.message, title, "Open Config", "Close", Messages.getErrorIcon())
    if (answer == Messages.YES) ConfigTarget.of(projectRoot, emptyList()).navigatable(project)?.navigate(true)
}
