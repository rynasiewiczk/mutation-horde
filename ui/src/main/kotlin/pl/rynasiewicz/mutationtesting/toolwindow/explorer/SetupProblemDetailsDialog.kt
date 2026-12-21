package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import pl.rynasiewicz.mutationtesting.controller.SetupProblem
import java.awt.Dimension
import javax.swing.Action
import javax.swing.JComponent

/** The adapter's raw output for a setup problem: read-only, monospaced, selectable and copyable. */
class SetupProblemDetailsDialog(project: Project, workspace: String, private val problem: SetupProblem) : DialogWrapper(project, false) {
    init {
        title = "Setup Problem: $workspace"
        isModal = false
        init()
    }

    override fun createCenterPanel(): JComponent {
        val text = JBTextArea(problem.raw).apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            font = com.intellij.openapi.editor.colors.EditorColorsManager.getInstance().globalScheme.getFont(com.intellij.openapi.editor.colors.EditorFontType.PLAIN)
        }
        return JBScrollPane(text).apply { preferredSize = Dimension(640, 280) }
    }

    override fun createActions(): Array<Action> = arrayOf(
        object : DialogWrapperAction("Copy to Clipboard") {
            override fun doAction(e: java.awt.event.ActionEvent?) {
                com.intellij.openapi.ide.CopyPasteManager.getInstance().setContents(java.awt.datatransfer.StringSelection(problem.raw))
            }
        },
        okAction.apply { putValue(Action.NAME, "Close") },
    )
}
