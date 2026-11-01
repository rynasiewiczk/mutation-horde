package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.icons.AllIcons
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
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.MutationConfig
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.config.isTrustedForMutationRuns
import pl.rynasiewicz.mutationtesting.controller.Freshness
import pl.rynasiewicz.mutationtesting.controller.PromptException
import pl.rynasiewicz.mutationtesting.controller.Watch
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.report.ScoreLevel
import pl.rynasiewicz.mutationtesting.runconfig.MutationRuns
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest
import pl.rynasiewicz.mutationtesting.runconfig.WorkspaceDiscovery
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.SearchTextField
import java.awt.BorderLayout
import javax.swing.event.DocumentEvent
import java.awt.datatransfer.StringSelection
import java.nio.file.Path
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
    private var loaded = Loaded(null, emptyMap())
    private val state = ExplorerState { load() }
    private val tree = Tree(DefaultTreeModel(DefaultMutableTreeNode()))
    private val tests = CheckBoxList<String>()
    private val note = JBLabel()
    private val search = SearchTextField(false)
    private var all: List<ExplorerRoot> = emptyList()

    /** The config and discovery the current roots were built from. */
    private data class Loaded(val config: MutationConfig?, val discoveries: Map<String, Discovery>)

    init {
        tree.isRootVisible = false
        tree.cellRenderer = Renderer()
        tree.addTreeSelectionListener { showTests() }
        val right = JPanel(BorderLayout()).apply {
            add(note, BorderLayout.NORTH)
            add(JBScrollPane(tests), BorderLayout.CENTER)
        }
        search.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = show(all)
        })
        val left = JPanel(BorderLayout()).apply {
            add(search, BorderLayout.NORTH)
            add(JBScrollPane(tree), BorderLayout.CENTER)
        }
        setContent(JBSplitter(true).apply { firstComponent = left; secondComponent = right })
        val group = DefaultActionGroup(
            action("Run", AllIcons.Actions.Execute) { run() },
            action("Copy as Prompt", AllIcons.Actions.Copy) { copyPrompt() },
            action("Refresh", AllIcons.Actions.Refresh) { reload() },
        )
        toolbar = ActionManager.getInstance().createActionToolbar(PLACE, group, true).also { it.targetComponent = this }.component
        state.onChange { roots -> ApplicationManager.getApplication().invokeLater { show(roots) } }
        state.connect(project, this)
    }

    fun reload() = ApplicationManager.getApplication().executeOnPooledThread { state.refresh() }

    private fun load(): List<ExplorerRoot> {
        val config = ConfigLoader.load(root, emptyList()).config
        if (config == null || !project.isTrustedForMutationRuns()) return emptyList<ExplorerRoot>().also { loaded = Loaded(config, emptyMap()) }
        val slots = project.service<MutationRuns>().slots
        val views = config.workspaces.orEmpty().map { workspace ->
            val wsRoot = RunRequest.workspaceRoot(root, workspace)
            WorkspaceView(
                workspace.name!!,
                WorkspaceDiscovery.of(slots, workspace, wsRoot),
                history(workspace, wsRoot).asRunHistory(),
                Watch.fingerprint(wsRoot, workspace.watch.orEmpty()),
                slots.isRunning(workspace.name),
                workspace.results!!.thresholds!!,
                workspace.adapter?.reportRoot,
            ) { Watch.hashFiles(wsRoot, it) }
        }
        loaded = Loaded(config, views.associate { it.name to it.discovery })
        return ExplorerModel.roots(views)
    }

    private fun history(workspace: Workspace, wsRoot: Path) =
        HistoryStore(wsRoot.resolve(workspace.storage!!.reports!!), workspace.name!!, workspace.storage)

    private fun show(roots: List<ExplorerRoot>) {
        all = roots
        val query = search.text
        val shown = ExplorerModel.filter(roots, query)
        tree.emptyText.text = ExplorerModel.emptyText(query) ?: com.intellij.util.ui.StatusText.getDefaultEmptyText()
        val top = DefaultMutableTreeNode()
        shown.forEach { r -> top.add(DefaultMutableTreeNode(r).also { node -> add(node, r.workspace, r.nodes) }) }
        tree.model = DefaultTreeModel(top)
        for (row in 0 until tree.rowCount) tree.expandRow(row)
        showTests()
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
    }

    private fun unticked(): Set<String> = (0 until tests.itemsCount).mapNotNull { i -> tests.getItemAt(i)?.takeUnless { tests.isItemSelected(it) } }.toSet()

    private fun workspace(name: String) = loaded.config?.workspaces.orEmpty().first { it.name == name }

    private fun run() {
        val selected = selected() ?: return
        val discovery = loaded.discoveries[selected.workspace] ?: return
        ExplorerLaunch.launch(project, ExplorerLaunch.settings(selected.workspace, selected.target.path, discovery, unticked()))
    }

    private fun copyPrompt() {
        val selected = selected() ?: return
        val workspace = workspace(selected.workspace)
        val wsRoot = RunRequest.workspaceRoot(root, workspace)
        val ticked = selected.target.tests.map { it.path } - unticked()
        try {
            CopyPasteManager.getInstance().setContents(StringSelection(ExplorerPrompt.text(workspace, selected.target.path, ticked, history(workspace, wsRoot), wsRoot)))
        } catch (e: PromptException) {
            Messages.showErrorDialog(project, e.message, COPY_TITLE)
        }
    }

    override fun dispose() = Unit

    private fun action(text: String, icon: javax.swing.Icon, perform: () -> Unit) = object : DumbAwareAction(text, null, icon) {
        override fun actionPerformed(e: AnActionEvent) = perform()
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
    }

    private class Renderer : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean) {
            when (val item = (value as? DefaultMutableTreeNode)?.userObject) {
                is ExplorerRoot -> {
                    append(item.workspace, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                    item.problems.forEach { append("  $it", SimpleTextAttributes.ERROR_ATTRIBUTES) }
                }
                is Selected -> {
                    val t = item.target
                    icon = when (t.freshness) {
                        Freshness.STALE -> AllIcons.General.Warning
                        Freshness.FRESH -> AllIcons.RunConfigurations.TestPassed
                        Freshness.NO_RUN -> AllIcons.RunConfigurations.TestNotRan
                    }
                    append(t.name)
                    append("  " + t.score.text, t.score.level?.let { SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, colour(it)) } ?: SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }
            }
        }

        private fun colour(level: ScoreLevel): JBColor = when (level) {
            ScoreLevel.HIGH -> JBColor.GREEN
            ScoreLevel.WARNING -> JBColor.ORANGE
            ScoreLevel.LOW -> JBColor.RED
        }
    }

    private companion object {
        const val PLACE = "MutationExplorer"
        const val COPY_TITLE = "Copy as Prompt"
    }
}
