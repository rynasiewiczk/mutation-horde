package pl.rynasiewicz.mutationtesting.wizard.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.HideableDecorator
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import pl.rynasiewicz.mutationtesting.wizard.PostFinishCheck
import pl.rynasiewicz.mutationtesting.wizard.SetupSummary
import java.awt.BorderLayout
import java.awt.event.ActionEvent
import javax.swing.AbstractAction
import javax.swing.Action
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel

/** The wizard's result: a checklist per workspace, with the raw command output folded away. */
class SetupResultDialog(private val project: Project, private val report: PostFinishCheck.Report) : DialogWrapper(project) {
    private val summary = SetupSummary.of(report)

    init {
        title = "Mutation Testing Setup"
        setOKButtonText("Close")
        init()
    }

    override fun createCenterPanel(): JComponent {
        val list = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        list.add(JBLabel(summary.headline, if (summary.ok) AllIcons.General.InspectionsOK else AllIcons.General.BalloonWarning, JBLabel.LEFT).apply { border = JBUI.Borders.emptyBottom(8) })
        for (ws in summary.workspaces) {
            list.add(JBLabel("<html><b>${ws.name}</b></html>").apply { border = JBUI.Borders.empty(6, 0, 2, 0) })
            for (line in ws.lines) {
                val icon = when (line.mark) {
                    SetupSummary.Mark.OK -> AllIcons.RunConfigurations.TestPassed
                    SetupSummary.Mark.FAILED -> AllIcons.RunConfigurations.TestFailed
                    SetupSummary.Mark.SKIPPED -> AllIcons.RunConfigurations.TestIgnored
                    SetupSummary.Mark.WARNING -> AllIcons.General.Warning
                }
                list.add(JBLabel("<html>${escape(line.text)}</html>", icon, JBLabel.LEFT).apply { border = JBUI.Borders.emptyLeft(12) })
            }
        }
        val details = JPanel(BorderLayout())
        val content = JBScrollPane(JBTextArea(report.text).apply { isEditable = false; rows = 12 })
        HideableDecorator(details, "Technical details", false).apply { setContentComponent(content); setOn(!summary.ok && report.configErrors.isNotEmpty()) }
        return JPanel(BorderLayout()).apply {
            add(list, BorderLayout.NORTH)
            add(details, BorderLayout.CENTER)
            preferredSize = JBUI.size(560, 320)
        }
    }

    override fun createActions(): Array<Action> {
        if (!summary.ok) return arrayOf(okAction)
        val open = object : AbstractAction("Open Mutation Explorer") {
            override fun actionPerformed(e: ActionEvent?) {
                ToolWindowManager.getInstance(project).getToolWindow("Mutation Explorer")?.activate(null)
                close(OK_EXIT_CODE)
            }
        }
        return arrayOf(open, okAction)
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
