package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import pl.rynasiewicz.mutationtesting.config.IgnoreMarkerDialect
import java.awt.Font
import javax.swing.JComponent
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/** Asks why a survivor is not worth killing, showing the exact comment that will be written above [line]. */
class IgnoreReasonDialog(
    project: Project,
    private val mutant: String,
    private val line: Int,
    private val filter: String?,
    private val dialect: IgnoreMarkerDialect,
) : DialogWrapper(project) {
    private val reasonField = JBTextField(REASON_COLUMNS).apply { emptyText.text = "e.g. equivalent mutant, logging only" }
    private val preview = JBLabel().apply {
        val scheme = EditorColorsManager.getInstance().globalScheme
        font = Font(scheme.editorFontName, Font.PLAIN, scheme.editorFontSize)
    }

    /** The reason as typed; read it after the dialog was accepted. */
    val reason: String get() = reasonField.text

    init {
        title = "Ignore Mutant"
        setOKButtonText("Ignore")
        init()
        reasonField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = onChange()
            override fun removeUpdate(e: DocumentEvent) = onChange()
            override fun changedUpdate(e: DocumentEvent) = onChange()
        })
        onChange()
    }

    private fun onChange() {
        preview.text = IgnoreMarker.preview(filter, reason, dialect)
        // No red error while the field is still empty on open: only the OK button waits for a reason.
        isOKActionEnabled = IgnoreMarker.validateReason(reason) == null
        if (reason.isNotBlank()) initValidation()
    }

    override fun createCenterPanel(): JComponent = panel {
        row("Mutant:") { label(mutant.lineSequence().firstOrNull().orEmpty()).applyToComponent { toolTipText = mutant } }
        row("Reason:") {
            cell(reasonField).align(AlignX.FILL).comment(
                "Written into the source as a comment. Ignored mutants are left out of the score; " +
                    "Audit Ignores later checks whether it is still needed.",
            )
        }
        row("Inserted above line $line:") { cell(preview) }
    }

    override fun getPreferredFocusedComponent(): JComponent = reasonField

    override fun doValidate(): ValidationInfo? =
        if (reason.isBlank()) null else IgnoreMarker.validateReason(reason)?.let { ValidationInfo(it, reasonField) }

    private companion object {
        const val REASON_COLUMNS = 40
    }
}
