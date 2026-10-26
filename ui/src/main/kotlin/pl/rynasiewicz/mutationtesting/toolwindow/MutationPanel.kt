package pl.rynasiewicz.mutationtesting.toolwindow

import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.util.Disposer
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.components.labels.LinkLabel
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import pl.rynasiewicz.mutationtesting.model.FolderNode
import pl.rynasiewicz.mutationtesting.model.TreeLoad
import pl.rynasiewicz.mutationtesting.run.BashCommand
import pl.rynasiewicz.mutationtesting.run.Commands
import pl.rynasiewicz.mutationtesting.run.ConsoleLauncher
import pl.rynasiewicz.mutationtesting.run.RunController
import pl.rynasiewicz.mutationtesting.run.loadTree
import pl.rynasiewicz.mutationtesting.run.TestStatus
import pl.rynasiewicz.mutationtesting.run.parseTestReport
import pl.rynasiewicz.mutationtesting.settings.MutationAppSettings
import pl.rynasiewicz.mutationtesting.settings.MutationConfigurable
import pl.rynasiewicz.mutationtesting.settings.MutationProjectSettings
import pl.rynasiewicz.mutationtesting.settings.message
import pl.rynasiewicz.mutationtesting.settings.validateSample
import pl.rynasiewicz.mutationtesting.update.updatePlugin
import java.awt.BorderLayout
import java.awt.event.MouseEvent
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.tree.DefaultMutableTreeNode

class MutationPanel(private val project: Project) : SimpleToolWindowPanel(true, true), Disposable {
    private val tree = FolderTree(::runInline)
    private val treeScroll = ScrollPaneFactory.createScrollPane(tree)
    private val treeArea = JPanel(BorderLayout())
    private val console: ConsoleView = TextConsoleBuilderFactory.getInstance().createBuilder(project).console
    private val runs = RunController(ConsoleLauncher(console)) {
        ApplicationManager.getApplication().invokeLater({
            finishTestRun()
            reload()
        }, project.disposed)
    }
    private val survivors = SurvivorsPanel(project) {
        MutationProjectSettings.getInstance(project).resolvedPaths().appRoot
    }
    private var loading = false
    private var pendingReport: Pair<Path, List<String>>? = null

    private fun openSettings() =
        ShowSettingsUtil.getInstance().showSettingsDialog(project, MutationConfigurable::class.java)

    init {
        Disposer.register(this, console)
        val mutationRun = MutationRunAction()
        val testRun = TestRunAction()
        val actions = DefaultActionGroup(mutationRun, testRun, CancelAction(), RefreshAction(), SettingsAction(), UpdateAction())
        PopupHandler.installPopupMenu(tree, DefaultActionGroup(mutationRun, testRun), "DartMutationTestingTree")
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean {
                val item = tree.selectedItem as? TestItem ?: return false
                if (RunAction.TEST_RUN !in enabledActions(selection(), runs.isRunning)) return false
                start(commands().testRun(listOf(item.test)))
                return true
            }
        }.installOn(tree)
        toolbar = ActionManager.getInstance().createActionToolbar("DartMutationTesting", actions, true)
            .also { it.targetComponent = this }.component
        setContent(OnePixelSplitter(true, 0.6f).apply {
            firstComponent = treeArea
            secondComponent = JBTabbedPane().apply {
                addTab("Console", console.component)
                addTab("Survivors", survivors)
            }
        })
        tree.addTreeSelectionListener { survivors.show(selectedFolder()) }
    }

    private fun commands(): Commands {
        val proj = MutationProjectSettings.getInstance(project)
        return Commands(MutationAppSettings.getInstance().state, proj.resolvedPaths(), proj.state.timeoutSecs)
    }

    private fun showInTreeArea(component: JComponent) {
        if (treeArea.componentCount == 1 && treeArea.getComponent(0) === component) return
        treeArea.removeAll()
        treeArea.add(component, BorderLayout.CENTER)
        treeArea.revalidate()
        treeArea.repaint()
    }

    /** Re-checks the settings paths and reloads the tree from tree.dart. */
    fun reload() {
        val missing = MutationProjectSettings.getInstance(project).resolvedPaths().missing(Files::exists)
        if (missing.isNotEmpty()) {
            showInTreeArea(messagePanel(missing.map { it.message() }, settingsLink = true))
            return
        }
        if (loading) return
        loading = true
        if (treeArea.componentCount == 0 || treeArea.getComponent(0) !== treeScroll) {
            showInTreeArea(messagePanel(listOf("Loading..."), error = false))
        }
        val command = commands().treeLoad()
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = loadTree(command)
            ApplicationManager.getApplication().invokeLater({
                loading = false
                when (result) {
                    is TreeLoad.Loaded -> {
                        tree.show(result.root)
                        survivors.show(selectedFolder())
                        showInTreeArea(treeScroll)
                    }
                    is TreeLoad.Failed -> showInTreeArea(messagePanel(listOf(result.message), settingsLink = true))
                }
            }, project.disposed)
        }
    }

    /** The selected folder, or the folder of the selected test file. */
    private fun selectedFolder(): FolderNode? = when (val item = tree.selectedItem) {
        is FolderItem -> item.node
        is TestItem -> ((tree.selectionPath?.parentPath?.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? FolderItem)?.node
        else -> null
    }

    private fun selection(): Selection = when (val item = tree.selectedItem) {
        is TestItem -> Selection.TestFile
        is FolderItem -> Selection.Folder(tree.tickedTests(item.node, nested = true).size)
        else -> Selection.None
    }

    /** False when another run is in progress. */
    private fun start(command: BashCommand): Boolean {
        if (runs.isRunning) {
            console.print("\nA run is already in progress.\n", ConsoleViewContentType.ERROR_OUTPUT)
            return false
        }
        console.clear()
        if (runs.start(command)) return true
        console.print("A run is already in progress.\n", ConsoleViewContentType.ERROR_OUTPUT)
        return false
    }

    /** Reads the finished plain test run's JSON report into the tree's per-test statuses. */
    private fun finishTestRun() {
        val (report, tests) = pendingReport ?: return
        pendingReport = null
        val lines = runCatching { Files.readAllLines(report) }.getOrDefault(emptyList())
        Files.deleteIfExists(report)
        val results = parseTestReport(lines, tests)
        tests.forEach { test -> results[test]?.let { tree.statuses[test] = it } ?: tree.statuses.remove(test) }
        tree.repaint()
    }

    private fun messagePanel(lines: List<String>, error: Boolean = true, settingsLink: Boolean = false): JComponent {
        val panel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(8)
        }
        lines.forEach { line ->
            panel.add(JBLabel(line).apply { if (error) foreground = JBUI.CurrentTheme.Validator.errorBorderColor() })
        }
        if (settingsLink) {
            panel.add(LinkLabel.create("Open settings") {
                openSettings()
            })
        }
        return panel
    }

    override fun dispose() {
        runs.cancel()
    }

    private abstract inner class PanelAction(
        text: String, description: String, icon: Icon, private val kind: RunAction?,
    ) : DumbAwareAction(text, description, icon) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = kind == null || kind in enabledActions(selection(), runs.isRunning)
        }
    }

    private inner class MutationRunAction :
        PanelAction("Run Mutation Testing", "Mutation-test the selected folder", AllIcons.Actions.Execute, RunAction.MUTATION_RUN) {
        override fun actionPerformed(e: AnActionEvent) {
            val folder = (tree.selectedItem as? FolderItem)?.node ?: return
            mutationRun(folder)
        }
    }

    private fun runInline(item: Any, action: RunAction) {
        if (action !in enabledActions(selection(), runs.isRunning)) {
            if (runs.isRunning) console.print("\nA run is already in progress.\n", ConsoleViewContentType.ERROR_OUTPUT)
            return
        }
        when (action) {
            RunAction.MUTATION_RUN -> (item as? FolderItem)?.let { mutationRun(it.node) }
            RunAction.TEST_RUN -> testRun(item)
            RunAction.CANCEL -> runs.cancel()
        }
    }

    private fun testRun(item: Any?) {
        val tests = when (item) {
            is TestItem -> listOf(item.test)
            is FolderItem -> tree.tickedTests(item.node, nested = true)
            else -> return
        }
        val report = Files.createTempFile("dart-mutation-tests", ".json")
        if (!start(commands().testRun(tests, report))) {
            Files.deleteIfExists(report)
            return
        }
        pendingReport = report to tests
        tests.forEach { tree.statuses[it] = TestStatus.RUNNING }
        tree.repaint()
    }

    private fun mutationRun(folder: FolderNode) {
        run {
            val options = MutationRunDialog(folder).takeIf { it.showAndGet() } ?: return
            if (options.tests.isEmpty()) {
                console.clear()
                console.print("No ticked tests cover ${folder.path}'s own files.\n", ConsoleViewContentType.ERROR_OUTPUT)
                return
            }
            start(commands().mutationRun(folder.path, options.nested, parseSample(options.sample), options.tests))
        }
    }

    private inner class TestRunAction :
        PanelAction("Run Tests", "Run flutter test on the selected test or folder's ticked tests", AllIcons.RunConfigurations.TestState.Run, RunAction.TEST_RUN) {
        override fun actionPerformed(e: AnActionEvent) = testRun(tree.selectedItem)
    }

    private inner class CancelAction :
        PanelAction("Cancel Run", "Stop the run and everything it started", AllIcons.Actions.Suspend, RunAction.CANCEL) {
        override fun actionPerformed(e: AnActionEvent) = runs.cancel()
    }

    private inner class SettingsAction :
        PanelAction("Settings", "Open the Dart Mutation Testing settings", AllIcons.General.Settings, null) {
        override fun actionPerformed(e: AnActionEvent) = openSettings()
    }

    private inner class UpdateAction :
        PanelAction("Update Plugin", "Reinstall this plugin from its zip, then offer a restart", AllIcons.Actions.Install, null) {
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = !runs.isRunning
        }

        override fun actionPerformed(e: AnActionEvent) =
            updatePlugin(project, MutationProjectSettings.getInstance(project).resolvedPaths().appRoot)
    }

    private inner class RefreshAction :
        PanelAction("Refresh", "Reload the folder tree", AllIcons.Actions.Refresh, null) {
        override fun actionPerformed(e: AnActionEvent) = reload()
    }

    /** Nested on/off and sample size for one mutation run, defaulted from the settings. */
    private inner class MutationRunDialog(private val folder: FolderNode) : DialogWrapper(project) {
        private val defaults = MutationProjectSettings.getInstance(project).state
        var nested = defaults.defaultRecursive
        var sample = defaults.defaultSample
        val tests get() = tree.tickedTests(folder, nested)

        init {
            title = "Mutation Testing: ${folder.path}"
            init()
        }

        override fun createCenterPanel() = panel {
            row { checkBox("Include nested folders").bindSelected(::nested) }
            row("Sample size:") {
                textField().bindText(::sample)
                    .comment("Empty runs every mutant")
                    .validationOnInput { validateSample(it.text)?.let(::error) }
                    .validationOnApply { validateSample(it.text)?.let(::error) }
            }
        }
    }
}
