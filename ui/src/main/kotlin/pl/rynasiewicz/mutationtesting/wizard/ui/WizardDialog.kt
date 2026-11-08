package pl.rynasiewicz.mutationtesting.wizard.ui

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.isTrustedForMutationRuns
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.JavaProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.RunSlots
import pl.rynasiewicz.mutationtesting.runconfig.NoLock
import pl.rynasiewicz.mutationtesting.wizard.AdapterDescriptor
import pl.rynasiewicz.mutationtesting.wizard.AdapterDescriptors
import pl.rynasiewicz.mutationtesting.wizard.FileChange
import pl.rynasiewicz.mutationtesting.wizard.PostFinishCheck
import pl.rynasiewicz.mutationtesting.wizard.RegenerateDiff
import pl.rynasiewicz.mutationtesting.wizard.WizardFlow
import pl.rynasiewicz.mutationtesting.wizard.WizardVerification
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.event.ActionEvent
import java.nio.file.Path
import javax.swing.AbstractAction
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JSpinner
import javax.swing.SpinnerNumberModel
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.table.AbstractTableModel

/** Swing over [WizardFlow]: one card per step, Back/Next, Finish only on the preview. */
class WizardDialog(private val project: Project, private val flow: WizardFlow) : DialogWrapper(project, true) {
    private val root: Path = Path.of(project.basePath!!)
    private val cards = CardLayout()
    private val body = JPanel(cards)
    private val errors = JBLabel().apply { foreground = JBColor.RED }
    private val table = JBTable(RowsModel())
    private val settings = JPanel(BorderLayout())
    private val changes = JBList<FileChange>()
    private val before = JBTextArea().apply { isEditable = false }
    private val after = JBTextArea().apply { isEditable = false }
    private val notes = JBTextArea().apply { isEditable = false; isOpaque = false }

    private val backAction = object : AbstractAction("Back") {
        override fun actionPerformed(e: ActionEvent) {
            flow.back()
            refresh()
        }
    }
    private val nextAction = object : AbstractAction("Next") {
        override fun actionPerformed(e: ActionEvent) {
            flow.next()
            refresh()
        }
    }

    init {
        title = "Set Up Mutation Testing"
        setOKButtonText("Finish")
        body.add(workspacesCard(), WizardFlow.Step.WORKSPACES.name)
        body.add(settings, WizardFlow.Step.SETTINGS.name)
        body.add(previewCard(), WizardFlow.Step.PREVIEW.name)
        init()
        refresh()
    }

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout()).apply {
        preferredSize = JBUI.size(760, 480)
        add(body, BorderLayout.CENTER)
        add(errors, BorderLayout.SOUTH)
    }

    override fun createActions(): Array<Action> = arrayOf(backAction, nextAction, okAction, cancelAction)

    private fun workspacesCard(): JComponent {
        val skipped = flow.skipped.joinToString("\n") { "Skipped ${it.root} (${it.descriptor.displayName}): ${it.reason}" }
        val buttons = JPanel().apply {
            add(javax.swing.JButton("Add Workspace...").apply { addActionListener { addManual() } })
            add(javax.swing.JButton("Custom Adapter...").apply { addActionListener { addCustom() } })
        }
        return JPanel(BorderLayout()).apply {
            add(JBLabel(if (flow.rows.isEmpty()) "No build marker found. Add a workspace or a custom adapter." else "Workspaces found in this project:"), BorderLayout.NORTH)
            add(JBScrollPane(table), BorderLayout.CENTER)
            add(
                JPanel(BorderLayout()).apply {
                    add(buttons, BorderLayout.NORTH)
                    if (skipped.isNotEmpty()) add(JBLabel("<html>${skipped.replace("\n", "<br>")}</html>").apply { foreground = JBColor.GRAY }, BorderLayout.SOUTH)
                },
                BorderLayout.SOUTH,
            )
        }
    }

    private fun addManual() {
        val combo = ComboBox(flow.available.toTypedArray()).apply {
            renderer = com.intellij.ui.SimpleListCellRenderer.create("") { it.displayName }
        }
        val rootField = JBTextField(".")
        val form = FormBuilder.createFormBuilder().addLabeledComponent("Adapter:", combo).addLabeledComponent("Root (relative):", rootField).panel
        val ok = object : DialogWrapper(project) {
            init { title = "Add Workspace"; init() }
            override fun createCenterPanel() = form
        }.showAndGet()
        if (ok) {
            flow.addManual(combo.item as AdapterDescriptor, rootField.text.trim().ifEmpty { "." })
            refresh()
        }
    }

    private fun addCustom() {
        val name = Messages.showInputDialog(project, "Workspace name:", "Custom Adapter", null) ?: return
        val rootPath = Messages.showInputDialog(project, "Root (relative to the project):", "Custom Adapter", null, ".", null) ?: return
        flow.addCustom(name.trim(), rootPath.trim().ifEmpty { "." })
        refresh()
    }

    private fun settingsCard(): JComponent {
        val form = FormBuilder.createFormBuilder()
        val jobs = JSpinner(SpinnerNumberModel(flow.jobs, 1, Int.MAX_VALUE, 1)).apply {
            addChangeListener { flow.jobs = value as Int; updateButtons() }
        }
        form.addLabeledComponent("Parallel jobs (this machine only):", jobs)
        for (row in flow.checked()) {
            form.addSeparator().addComponent(JBLabel("${row.name} (${row.root})"))
            val descriptor = row.descriptor
            if (descriptor == null) {
                form.addComponent(JBLabel("Custom adapter: describe and run are filled in by hand after Finish."))
                continue
            }
            for (q in descriptor.questions) {
                val field = JBTextField(flow.answer(row, q.id))
                field.document.addDocumentListener(onChange { flow.setAnswer(row, q.id, field.text) })
                form.addLabeledComponent("${q.label}:", field)
            }
            flow.timeout(row)?.let { t ->
                val spinner = JSpinner(SpinnerNumberModel(t, 1, 86_400, 10))
                spinner.addChangeListener { flow.setTimeout(row, spinner.value as Int); updateButtons() }
                form.addLabeledComponent("Mutant timeout (seconds):", spinner)
            }
        }
        return JBScrollPane(form.panel)
    }

    private fun previewCard(): JComponent {
        changes.cellRenderer = com.intellij.ui.SimpleListCellRenderer.create("") { c ->
            val kind = when {
                c.before == null -> "new"
                c.after == null -> "removed"
                else -> "changed"
            }
            "${root.relativize(c.path).toString().replace('\\', '/')} ($kind)"
        }
        changes.addListSelectionListener {
            val c = changes.selectedValue
            before.text = c?.before.orEmpty()
            after.text = c?.after.orEmpty()
        }
        val sides = JBSplitter(false).apply {
            firstComponent = JBScrollPane(before)
            secondComponent = JBScrollPane(after)
        }
        return JPanel(BorderLayout()).apply {
            add(JBSplitter(true, 0.3f).apply { firstComponent = JBScrollPane(changes); secondComponent = sides }, BorderLayout.CENTER)
            add(notes, BorderLayout.SOUTH)
        }
    }

    private fun showPreview() {
        val preview = flow.preview as? RegenerateDiff.Result.Preview
        changes.setListData(preview?.changes.orEmpty().toTypedArray())
        if (preview != null && preview.changes.isNotEmpty()) changes.selectedIndex = 0
        showNotes(preview, listOf("Checking prerequisites..."))
        // Probing starts processes; keep it off the EDT and drop a result that arrives after Back.
        val check = flow.prerequisiteCheck()
        com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
            val warnings = check.run()
            com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater({
                if (flow.step == WizardFlow.Step.PREVIEW && flow.preview === preview) showNotes(preview, warnings)
            }, com.intellij.openapi.application.ModalityState.any())
        }
    }

    private fun showNotes(preview: RegenerateDiff.Result.Preview?, prerequisites: List<String>) {
        notes.text = (
            preview?.warnings.orEmpty() +
                preview?.manualMerges.orEmpty().map { "${it.adapter}: ${it.reason}; merge the bundled version by hand." } +
                prerequisites
            ).joinToString("\n")
    }

    private fun refresh() {
        when (flow.step) {
            WizardFlow.Step.SETTINGS -> {
                settings.removeAll()
                settings.add(settingsCard(), BorderLayout.CENTER)
                settings.revalidate()
            }
            WizardFlow.Step.PREVIEW -> showPreview()
            WizardFlow.Step.WORKSPACES -> (table.model as AbstractTableModel).fireTableDataChanged()
            WizardFlow.Step.PREREQUISITES -> Unit
        }
        cards.show(body, flow.step.name)
        updateButtons()
    }

    private fun updateButtons() {
        errors.text = flow.errors().joinToString("; ")
        backAction.isEnabled = flow.step != WizardFlow.Step.WORKSPACES
        nextAction.isEnabled = flow.canNext()
        isOKActionEnabled = flow.canFinish()
    }

    override fun doOKAction() {
        if (!flow.canFinish()) return
        val finished = try {
            flow.finish()
        } catch (e: Exception) {
            Messages.showErrorDialog(project, "Nothing was written: ${e.message ?: e}", "Mutation Testing Setup")
            return
        }
        LocalFileSystem.getInstance().refreshNioFiles(finished.written, true, true, null)
        if (finished.refused) {
            Messages.showWarningDialog(project, finished.failure.orEmpty(), "Mutation Testing Setup")
            refresh()
            return
        }
        finished.failure?.let { failure ->
            fun list(paths: List<Path>) = paths.joinToString("\n") { "  " + root.relativize(it).toString().replace('\\', '/') }.ifEmpty { "  (none)" }
            Messages.showErrorDialog(
                project,
                "Writing stopped: $failure\n\nWritten:\n${list(finished.written)}\n\nNot written:\n${list(finished.notWritten)}",
                "Mutation Testing Setup",
            )
            super.doOKAction()
            return
        }
        super.doOKAction()
        afterFinish(project, finished)
    }

    private fun onChange(block: () -> Unit) = object : DocumentListener {
        override fun insertUpdate(e: DocumentEvent) = changed()
        override fun removeUpdate(e: DocumentEvent) = changed()
        override fun changedUpdate(e: DocumentEvent) = changed()
        private fun changed() {
            block()
            updateButtons()
        }
    }

    private inner class RowsModel : AbstractTableModel() {
        private val columns = listOf("", "Name", "Root", "Adapter")
        override fun getRowCount() = flow.rows.size
        override fun getColumnCount() = columns.size
        override fun getColumnName(column: Int) = columns[column]
        override fun getColumnClass(column: Int) = if (column == 0) java.lang.Boolean::class.java else String::class.java
        override fun isCellEditable(row: Int, column: Int) = column == 0
        override fun getValueAt(row: Int, column: Int): Any {
            val r = flow.rows[row]
            return when (column) {
                0 -> r.checked
                1 -> r.name
                2 -> r.root
                else -> r.descriptor?.displayName ?: "Custom adapter"
            }
        }
        override fun setValueAt(value: Any?, row: Int, column: Int) {
            flow.setChecked(flow.rows[row], value == true)
            updateButtons()
        }
    }

    companion object {
        /** Opens the wizard for [project]; the descriptors come from the plugin's bundle. */
        fun show(project: Project) {
            val base = Path.of(project.basePath ?: return)
            val flow = WizardFlow(base, AdapterDescriptors.bundled(), mainRoot = base)
            WizardDialog(project, flow).show()
        }

        /**
         * After writing: a custom workspace opens the committed file to finish by hand; otherwise the
         * prerequisites are re-checked and, in a trusted project, each workspace verified.
         */
        private fun afterFinish(project: Project, finished: WizardFlow.Finished) {
            val base = Path.of(project.basePath!!)
            val committed = base.resolve(ConfigFiles.COMMITTED)
            if (finished.custom) {
                LocalFileSystem.getInstance().refreshAndFindFileByNioFile(committed)?.let { FileEditorManager.getInstance(project).openFile(it, true) }
            }
            ProgressManager.getInstance().run(
                object : Task.Backgroundable(project, "Verifying mutation testing setup", true) {
                    override fun run(indicator: ProgressIndicator) {
                        val verification = WizardVerification(CommandRunner(JavaProcessLauncher(), RunSlots(), NoLock), { project.isTrustedForMutationRuns() })
                        val report = PostFinishCheck(verification).run(base, finished)
                        com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater {
                            if (report.ok) {
                                Messages.showInfoMessage(project, report.text, "Mutation Testing Setup")
                            } else {
                                Messages.showWarningDialog(project, report.text, "Mutation Testing Setup")
                            }
                        }
                    }
                },
            )
        }
    }
}
