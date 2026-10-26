package pl.rynasiewicz.mutationtesting.toolwindow

import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.ui.content.ContentFactory
import pl.rynasiewicz.mutationtesting.settings.MutationSettingsListener
import pl.rynasiewicz.mutationtesting.update.installedVersion

class MutationToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = MutationPanel(project)
        Disposer.register(toolWindow.disposable, panel)
        val connection = project.messageBus.connect(toolWindow.disposable)
        connection.subscribe(MutationSettingsListener.TOPIC, MutationSettingsListener { panel.reload() })
        // The tree reloads each time the tool window is opened; there is no file watching.
        connection.subscribe(ToolWindowManagerListener.TOPIC, object : ToolWindowManagerListener {
            override fun toolWindowShown(shown: ToolWindow) {
                if (shown.id == toolWindow.id) panel.reload()
            }
        })
        // A single content's display name shows in the header after the tool window title.
        val version = installedVersion()?.let { "v$it" } ?: ""
        toolWindow.contentManager.addContent(ContentFactory.getInstance().createContent(panel, version, false))
        panel.reload()
    }
}
