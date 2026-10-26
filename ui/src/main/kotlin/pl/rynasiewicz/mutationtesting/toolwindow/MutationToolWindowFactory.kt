package pl.rynasiewicz.mutationtesting.toolwindow

import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.labels.LinkLabel
import com.intellij.ui.content.ContentFactory
import com.intellij.util.ui.JBUI
import pl.rynasiewicz.mutationtesting.settings.MutationConfigurable
import pl.rynasiewicz.mutationtesting.settings.MutationProjectSettings
import pl.rynasiewicz.mutationtesting.settings.MutationSettingsListener
import pl.rynasiewicz.mutationtesting.settings.message
import java.awt.BorderLayout
import java.nio.file.Files
import javax.swing.BoxLayout
import javax.swing.JPanel

class MutationToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val root = JBPanel<JBPanel<*>>(BorderLayout())
        fun refresh() {
            root.removeAll()
            root.add(body(project), BorderLayout.NORTH)
            root.revalidate()
            root.repaint()
        }
        refresh()
        project.messageBus.connect(toolWindow.disposable)
            .subscribe(MutationSettingsListener.TOPIC, MutationSettingsListener { refresh() })
        toolWindow.contentManager.addContent(ContentFactory.getInstance().createContent(root, "", false))
    }

    private fun body(project: Project): JPanel {
        val panel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(8)
        }
        val missing = MutationProjectSettings.getInstance(project).resolvedPaths().missing(Files::exists)
        if (missing.isEmpty()) {
            panel.add(JBLabel("No folders loaded yet."))
            return panel
        }
        missing.forEach { panel.add(JBLabel(it.message()).apply { foreground = JBUI.CurrentTheme.Validator.errorBorderColor() }) }
        panel.add(LinkLabel.create("Open settings") {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, MutationConfigurable::class.java)
        })
        return panel
    }
}
