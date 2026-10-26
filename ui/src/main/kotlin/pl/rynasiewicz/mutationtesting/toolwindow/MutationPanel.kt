package pl.rynasiewicz.mutationtesting.toolwindow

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
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.labels.LinkLabel
import com.intellij.util.ui.JBUI
import pl.rynasiewicz.mutationtesting.model.TreeLoad
import pl.rynasiewicz.mutationtesting.run.Commands
import pl.rynasiewicz.mutationtesting.run.loadTree
import pl.rynasiewicz.mutationtesting.settings.MutationAppSettings
import pl.rynasiewicz.mutationtesting.settings.MutationConfigurable
import pl.rynasiewicz.mutationtesting.settings.MutationProjectSettings
import pl.rynasiewicz.mutationtesting.settings.message
import java.nio.file.Files
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel

class MutationPanel(private val project: Project) : SimpleToolWindowPanel(true, true), Disposable {
    private val tree = FolderTree()
    private val treeScroll = ScrollPaneFactory.createScrollPane(tree)
    private var loading = false

    init {
        val actions = DefaultActionGroup(RefreshAction())
        toolbar = ActionManager.getInstance().createActionToolbar("DartMutationTesting", actions, true)
            .also { it.targetComponent = this }.component
    }

    fun commands(): Commands {
        val proj = MutationProjectSettings.getInstance(project)
        return Commands(MutationAppSettings.getInstance().state, proj.resolvedPaths(), proj.state.timeoutSecs)
    }

    /** Re-checks the settings paths and reloads the tree from tree.dart. */
    fun reload() {
        val missing = MutationProjectSettings.getInstance(project).resolvedPaths().missing(Files::exists)
        if (missing.isNotEmpty()) {
            setContent(messagePanel(missing.map { it.message() }, settingsLink = true))
            return
        }
        if (loading) return
        loading = true
        if (content !== treeScroll) setContent(messagePanel(listOf("Loading..."), error = false))
        val command = commands().treeLoad()
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = loadTree(command)
            ApplicationManager.getApplication().invokeLater({
                loading = false
                when (result) {
                    is TreeLoad.Loaded -> {
                        tree.show(result.root)
                        setContent(treeScroll)
                    }
                    is TreeLoad.Failed -> setContent(messagePanel(listOf(result.message), settingsLink = true))
                }
            }, project.disposed)
        }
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
                ShowSettingsUtil.getInstance().showSettingsDialog(project, MutationConfigurable::class.java)
            })
        }
        return panel
    }

    override fun dispose() {}

    private inner class RefreshAction : DumbAwareAction("Refresh", "Reload the folder tree", AllIcons.Actions.Refresh) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun actionPerformed(e: AnActionEvent) = reload()
    }
}
