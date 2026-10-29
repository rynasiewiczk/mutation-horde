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
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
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
import pl.rynasiewicz.mutationtesting.run.SessionRun
import pl.rynasiewicz.mutationtesting.run.runMark
import pl.rynasiewicz.mutationtesting.run.runPassed
import pl.rynasiewicz.mutationtesting.run.snapshotFiles
import pl.rynasiewicz.mutationtesting.run.loadTree
import pl.rynasiewicz.mutationtesting.run.TestStatus
import pl.rynasiewicz.mutationtesting.run.parseTestReport
import pl.rynasiewicz.mutationtesting.settings.MutationAppSettings
import pl.rynasiewicz.mutationtesting.settings.MutationConfigurable
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.controller.PromptException
import com.intellij.openapi.ui.Messages
import pl.rynasiewicz.mutationtesting.settings.MutationProjectSettings
import pl.rynasiewicz.mutationtesting.settings.message
import pl.rynasiewicz.mutationtesting.settings.validateSample
import pl.rynasiewicz.mutationtesting.update.DISTRIBUTIONS_DIR
import pl.rynasiewicz.mutationtesting.update.installPlugin
import java.awt.BorderLayout
import java.awt.event.MouseEvent
import java.nio.file.Files
import java.awt.datatransfer.StringSelection
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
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
    private val runs = RunController(ConsoleLauncher(console) { progress ->
        ApplicationManager.getApplication().invokeLater({ tree.showProgress(progress) }, project.disposed)
    }) { code ->
        ApplicationManager.getApplication().invokeLater({
            finishTestRun()
            finishPluginBuild(code)
            pendingMutation = pendingMutation?.copy(exitCode = code)
            tree.mutatingFolder = null
            tree.mutatingTests = emptySet()
            reload()
        }, project.disposed)
    }
    private val tabs = JBTabbedPane()
    private val survivors = SurvivorsPanel(project) {
        MutationProjectSettings.getInstance(project).resolvedPaths().appRoot
    }
    private var loading = false
    private var pendingReport: Pair<Path, List<String>>? = null
    private var pendingInstall: Path? = null
    private var pendingMutation: PendingMutation? = null

    /** This session's finished mutation runs, oldest first. */
    private val sessionRuns = mutableListOf<SessionRun>()

    private data class PendingMutation(
        val folder: String, val nested: Boolean, val tests: List<String>, val started: Instant, val exitCode: Int? = null,
    )

    private fun openSettings() =
        ShowSettingsUtil.getInstance().showSettingsDialog(project, MutationConfigurable::class.java)

    init {
        Disposer.register(this, console)
        val mutationRun = MutationRunAction()
        val testRun = TestRunAction()
        val copyForClaude = CopyForClaudeAction()
        val actions = DefaultActionGroup(mutationRun, testRun, CancelAction(), RefreshAction(), copyForClaude, SettingsAction(), BuildAndUpdateAction())
        PopupHandler.installPopupMenu(tree, DefaultActionGroup(mutationRun, testRun, copyForClaude), "DartMutationTestingTree")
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
            secondComponent = tabs.apply {
                addTab("Console", JPanel(BorderLayout()).also { panel ->
                    // The console's own actions: scroll to end, soft-wrap, clear, copy-friendly print settings.
                    val consoleBar = ActionManager.getInstance()
                        .createActionToolbar("DartMutationTestingConsole", DefaultActionGroup(*console.createConsoleActions()), false)
                    consoleBar.targetComponent = console.component
                    panel.add(consoleBar.component, BorderLayout.WEST)
                    panel.add(console.component, BorderLayout.CENTER)
                })
                addTab("Survivors", survivors)
            }
        })
        tree.addTreeSelectionListener { showSurvivors() }
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            // dart_mutant rewrites lib/ files mid-run; the snapshot taken after it decides what changed.
            override fun after(events: List<VFileEvent>) {
                if (!runs.isRunning && sessionRuns.isNotEmpty()) refreshMarks()
            }
        })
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
                        finishMutationRun(result.root)
                        showSurvivors()
                        showInTreeArea(treeScroll)
                    }
                    is TreeLoad.Failed -> showInTreeArea(messagePanel(listOf(result.message), settingsLink = true))
                }
            }, project.disposed)
        }
    }

    /** Fills the Survivors tab and switches to it when the selected folder has survivors to show. */
    private fun showSurvivors() {
        val folder = selectedFolder()
        survivors.show(folder)
        if (folder?.lastRun?.survivors?.isNotEmpty() == true) tabs.selectedComponent = survivors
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

    /** Once the tree reloads after a mutation run, records its result and the files it covered. */
    private fun finishMutationRun(root: FolderNode) {
        val pending = pendingMutation ?: return
        val exitCode = pending.exitCode ?: return
        pendingMutation = null
        val passed = runPassed(findFolder(root, pending.folder)?.lastRun, pending.started, exitCode)
        val appRoot = MutationProjectSettings.getInstance(project).resolvedPaths().appRoot
        ApplicationManager.getApplication().executeOnPooledThread {
            val snapshot = snapshotFiles(appRoot, pending.folder, pending.nested, pending.tests)
            ApplicationManager.getApplication().invokeLater({
                sessionRuns += SessionRun(pending.folder, pending.nested, pending.tests, passed, snapshot)
                refreshMarks()
            }, project.disposed)
        }
    }

    private fun findFolder(node: FolderNode, path: String): FolderNode? =
        if (node.path == path) node else node.children.firstNotNullOfOrNull { findFolder(it, path) }

    /** Re-hashes every session run's files off the EDT and repaints the tree's dots. */
    private fun refreshMarks() {
        val runsNow = sessionRuns.toList()
        val appRoot = MutationProjectSettings.getInstance(project).resolvedPaths().appRoot
        ApplicationManager.getApplication().executeOnPooledThread {
            val marked = runsNow.map { it to runMark(it, snapshotFiles(appRoot, it.folder, it.nested, it.tests)) }
            ApplicationManager.getApplication().invokeLater({
                // Later runs overwrite earlier ones for the same folder or test.
                tree.folderMarks = marked.associate { (run, mark) -> run.folder to mark }
                tree.testMarks = marked.flatMap { (run, mark) -> run.tests.map { it to mark } }.toMap()
                tree.repaint()
            }, project.disposed)
        }
    }

    /** After a successful Build and Update, installs the zip it just built. */
    private fun finishPluginBuild(exitCode: Int) {
        val source = pendingInstall ?: return
        pendingInstall = null
        if (exitCode == 0) installPlugin(project, source)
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
        PanelAction("Run Mutation Testing", "Mutation-test the selected folder", AllIcons.Actions.StartDebugger, RunAction.MUTATION_RUN) {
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
            RunAction.MUTATION_RUN -> (item as? FolderItem)?.let { mutationRun(it.node, withDialog = false) }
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

    /** [withDialog] false runs straight away with the settings' defaults (the inline button). */
    private fun mutationRun(folder: FolderNode, withDialog: Boolean = true) {
        run {
            val options = if (withDialog) {
                val dialog = MutationRunDialog(folder).takeIf { it.showAndGet() } ?: return
                RunOptions(dialog.nested, dialog.sample, dialog.tests)
            } else {
                val defaults = MutationProjectSettings.getInstance(project).state
                val nested = defaults.defaultRecursive && !folder.isFile
                RunOptions(nested, defaults.defaultSample, tree.tickedTests(folder, nested))
            }
            if (options.tests.isEmpty()) {
                console.clear()
                console.print("No ticked tests cover ${folder.path}'s own files.\n", ConsoleViewContentType.ERROR_OUTPUT)
                return
            }
            val started = Instant.now()
            if (start(commands().mutationRun(folder.path, options.nested, parseSample(options.sample), options.tests))) {
                pendingMutation = PendingMutation(folder.path, options.nested, options.tests, started)
                tree.mutatingFolder = folder.path
                tree.mutatingTests = options.tests.toSet()
                tree.repaint()
            }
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

    private inner class BuildAndUpdateAction :
        PanelAction("Build and Update Plugin", "Run ./gradlew buildPlugin, then install the new zip and offer a restart", AllIcons.Actions.Compile, null) {
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = !runs.isRunning
        }

        override fun actionPerformed(e: AnActionEvent) {
            val paths = MutationProjectSettings.getInstance(project).resolvedPaths()
            if (start(commands().pluginBuild())) pendingInstall = paths.appRoot.resolve(DISTRIBUTIONS_DIR)
        }
    }

    private inner class CopyForClaudeAction :
        PanelAction("Copy for Claude", "Copy the selected folder's last run, tests and survivors as a Claude Code prompt", AllIcons.Actions.Copy, null) {
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = selectedFolder() != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            val folder = selectedFolder() ?: return
            val appRoot = MutationProjectSettings.getInstance(project).resolvedPaths().appRoot
            val workspace = ConfigLoader.load(appRoot, emptyList()).config?.workspaces?.firstOrNull()
            val template = workspace?.prompts?.values?.firstOrNull()
                ?: return Messages.showErrorDialog(project, "No prompt template under \"prompts\" in the mutation config", "Copy for Claude")
            val prompt = try {
                claudePrompt(template, folder, tree.tickedTests(folder, nested = true), ZoneId.systemDefault(), appRoot.toString())
            } catch (e: PromptException) {
                return Messages.showErrorDialog(project, e.message, "Copy for Claude")
            }
            CopyPasteManager.getInstance().setContents(StringSelection(prompt))
        }
    }

    private inner class RefreshAction :
        PanelAction("Refresh", "Reload the folder tree", AllIcons.Actions.Refresh, null) {
        override fun actionPerformed(e: AnActionEvent) = reload()
    }

    private class RunOptions(val nested: Boolean, val sample: String, val tests: List<String>)

    /** Nested on/off and sample size for one mutation run, defaulted from the settings. */
    private inner class MutationRunDialog(private val folder: FolderNode) : DialogWrapper(project) {
        private val defaults = MutationProjectSettings.getInstance(project).state
        var nested = defaults.defaultRecursive && !folder.isFile
        var sample = defaults.defaultSample
        val tests get() = tree.tickedTests(folder, nested)

        init {
            title = "Mutation Testing: ${folder.path}"
            init()
        }

        override fun createCenterPanel() = panel {
            row { checkBox("Include nested folders").bindSelected(::nested) }.visible(!folder.isFile)
            row("Sample size:") {
                textField().bindText(::sample)
                    .comment("Empty runs every mutant")
                    .validationOnInput { validateSample(it.text)?.let(::error) }
                    .validationOnApply { validateSample(it.text)?.let(::error) }
            }
        }
    }
}
