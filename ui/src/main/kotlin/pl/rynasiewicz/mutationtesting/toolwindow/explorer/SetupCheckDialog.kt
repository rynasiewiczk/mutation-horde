package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.panel
import pl.rynasiewicz.mutationtesting.wizard.PrerequisiteCheck
import pl.rynasiewicz.mutationtesting.wizard.SetupCheck
import javax.swing.JComponent

/** The Check Setup result: one row per prerequisite, with the fix-it line under a failed one. */
class SetupCheckDialog(project: Project, private val report: SetupCheck.Report) : DialogWrapper(project) {
    init {
        title = report.title
        init()
    }

    override fun createCenterPanel(): JComponent = panel {
        report.rows.forEach { row ->
            row {
                label("${mark(row.status)} ${row.description}")
            }
            row.detail?.takeIf { row.status != PrerequisiteCheck.Status.OK }?.let { row { cell(JBLabel(it)).comment(row.fixIt) } }
                ?: row.fixIt?.let { row { comment(it) } }
        }
        if (report.skipped > 0) row { comment("$SKIPPED_PREFIX${report.skipped}") }
    }

    companion object {
        private const val SKIPPED_PREFIX = "Not checked until the project is trusted: "
        private const val NO_ADAPTER = "No bundled adapter is installed in this project, so there is nothing to check."
        private const val NO_ADAPTER_TITLE = "Check Setup"

        private fun mark(status: PrerequisiteCheck.Status) = if (status == PrerequisiteCheck.Status.OK) "OK" else "Missing"

        fun show(project: Project, report: SetupCheck.Report?) {
            if (report == null) Messages.showInfoMessage(project, NO_ADAPTER, NO_ADAPTER_TITLE) else SetupCheckDialog(project, report).show()
        }
    }
}
