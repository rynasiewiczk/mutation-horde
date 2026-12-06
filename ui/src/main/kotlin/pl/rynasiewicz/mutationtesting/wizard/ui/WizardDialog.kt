package pl.rynasiewicz.mutationtesting.wizard.ui

import com.intellij.openapi.util.text.StringUtil
import pl.rynasiewicz.mutationtesting.MutationTerms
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
import pl.rynasiewicz.mutationtesting.wizard.ConfigGenerator
import pl.rynasiewicz.mutationtesting.wizard.CustomAdapterSkeleton
import pl.rynasiewicz.mutationtesting.wizard.FileChange
import pl.rynasiewicz.mutationtesting.wizard.PostFinishCheck
import pl.rynasiewicz.mutationtesting.wizard.PrerequisiteGuide
import pl.rynasiewicz.mutationtesting.wizard.RegenerateDiff
import pl.rynasiewicz.mutationtesting.wizard.WizardFlow
import pl.rynasiewicz.mutationtesting.wizard.WizardVerification
import pl.rynasiewicz.mutationtesting.wizard.WorkspaceDetection
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.datatransfer.StringSelection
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
    private val errors = JBTextArea().apply { isEditable = false; isOpaque = false; lineWrap = true; wrapStyleWord = true; foreground = JBColor.RED }
    private val infos = JBLabel().apply { foreground = JBColor.GRAY }
    private val table = JBTable(RowsModel())
    private val settings = JPanel(BorderLayout())
    private val changes = JBList<FileChange>()
    private val previewCards = CardLayout()
    private val previewBody = JPanel(previewCards)
    private val refusal = JBLabel().apply { verticalAlignment = javax.swing.SwingConstants.TOP }
    private val before = JBTextArea().apply { isEditable = false }
    private val after = JBTextArea().apply { isEditable = false }
    private val notes = JBTextArea().apply { isEditable = false; isOpaque = false; foreground = JBColor.ORANGE }
    private val prereqModel = PrerequisitesModel()
    private val prereqTable = JBTable(prereqModel)
    private val prereqBanner = JBLabel().apply { foreground = JBColor.ORANGE }
    private val prereqMessage = JBTextArea().apply { isEditable = false; isOpaque = false; lineWrap = true }
    private val openDocs = javax.swing.JButton("Open Docs")
    private val copyCommand = javax.swing.JButton("Copy Command")
    private val runCommand = javax.swing.JButton("Run...")
    private val recheck = javax.swing.JButton("Re-check")
    private var prereqBusy = false

    private val backAction = object : AbstractAction("Back") {
        override fun actionPerformed(e: ActionEvent) {
            flow.back()
            refresh()
        }
    }
    private val nextAction = object : AbstractAction("Next") {
        override fun actionPerformed(e: ActionEvent) {
            if (flow.step == WizardFlow.Step.WORKSPACES) {
                // Entering the prerequisites step probes tools (starts processes): keep it off the EDT.
                ProgressManager.getInstance().runProcessWithProgressSynchronously({ flow.next() }, "Checking prerequisites", false, project)
            } else {
                flow.next()
            }
            refresh()
        }
    }

    init {
        title = "Set Up Mutation Testing"
        setOKButtonText("Finish")
        body.add(workspacesCard(), WizardFlow.Step.WORKSPACES.name)
        body.add(prerequisitesCard(), WizardFlow.Step.PREREQUISITES.name)
        body.add(settings, WizardFlow.Step.SETTINGS.name)
        body.add(previewCard(), WizardFlow.Step.PREVIEW.name)
        init()
        refresh()
    }

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout()).apply {
        preferredSize = JBUI.size(760, 480)
        add(body, BorderLayout.CENTER)
        add(
            JPanel(BorderLayout()).apply {
                add(infos, BorderLayout.NORTH)
                add(errors, BorderLayout.SOUTH)
            },
            BorderLayout.SOUTH,
        )
    }

    override fun createActions(): Array<Action> = arrayOf(backAction, nextAction, okAction, cancelAction)

    private fun workspacesCard(): JComponent {
        val skipped = flow.skipped.joinToString("\n") { "Skipped ${it.root} (${it.descriptor.displayName}): ${it.reason}" }
        val buttons = JPanel().apply {
            add(javax.swing.JButton("Add Workspace...").apply { addActionListener { addManual() } })
            add(javax.swing.JButton("Custom Adapter...").apply { addActionListener { addCustom() } })
        }
        return JPanel(BorderLayout()).apply {
            add(JBLabel("<html>${WorkspaceDetection.HEADER}<br>${if (flow.rows.isEmpty()) WorkspaceDetection.emptyStateText(flow.available) else ""}</html>"), BorderLayout.NORTH)
            add(JBScrollPane(table), BorderLayout.CENTER)
            add(
                JPanel(BorderLayout()).apply {
                    add(buttons, BorderLayout.NORTH)
                    if (skipped.isNotEmpty()) add(skippedNotes(skipped), BorderLayout.SOUTH)
                },
                BorderLayout.SOUTH,
            )
        }
    }

    /** The skipped-root notes in a read-only area of at most [SKIPPED_ROWS] rows; more scroll, so they never stretch the dialog. */
    private fun skippedNotes(text: String): JComponent {
        val area = JBTextArea(text).apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            foreground = JBColor.GRAY
            rows = minOf(SKIPPED_ROWS, text.lines().size)
        }
        return JBScrollPane(area).apply {
            val row = area.getFontMetrics(area.font).height
            preferredSize = java.awt.Dimension(preferredSize.width, row * area.rows + insets.top + insets.bottom)
        }
    }

    private fun addManual() {
        val combo = ComboBox(flow.available.toTypedArray()).apply {
            renderer = com.intellij.ui.dsl.listCellRenderer.textListCellRenderer { it.displayName }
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
        val nameField = JBTextField()
        val rootField = JBTextField(".")
        val form = FormBuilder.createFormBuilder()
            .addComponent(JBLabel("<html>Use a custom adapter when no bundled one fits. After Finish the config file opens<br>with the adapter commands left empty for you to fill in.</html>"))
            .addLabeledComponent("Workspace name:", nameField)
            .addLabeledComponent("Root (relative to the project):", rootField).panel
        val projectRoot = Path.of(project.basePath!!)
        val ok = object : DialogWrapper(project) {
            init { title = "Custom Adapter"; init() }
            override fun createCenterPanel() = form
            override fun getPreferredFocusedComponent() = nameField
            override fun doValidateAll(): List<com.intellij.openapi.ui.ValidationInfo> {
                val reasons = CustomAdapterSkeleton.validate(nameField.text, rootField.text, flow.rows.map { it.name }, projectRoot)
                return reasons.map { com.intellij.openapi.ui.ValidationInfo(it, if (it == CustomAdapterSkeleton.ROOT_OUTSIDE) rootField else nameField) }
            }
        }.showAndGet()
        if (ok) {
            flow.addCustom(nameField.text.trim(), rootField.text.trim().ifEmpty { "." })
            refresh()
        }
    }

    private fun prerequisitesCard(): JComponent {
        prereqTable.selectionModel.selectionMode = javax.swing.ListSelectionModel.SINGLE_SELECTION
        prereqTable.selectionModel.addListSelectionListener { updatePrerequisiteButtons() }
        openDocs.addActionListener { selectedPrerequisite()?.docs?.let(com.intellij.ide.BrowserUtil::browse) }
        copyCommand.addActionListener {
            selectedPrerequisite()?.copyText?.let { com.intellij.openapi.ide.CopyPasteManager.getInstance().setContents(StringSelection(it)) }
        }
        runCommand.addActionListener { selectedPrerequisite()?.let(::confirmAndRun) }
        recheck.addActionListener { inBackground("Re-checking prerequisites") { it.recheck() } }
        val buttons = JPanel().apply { add(openDocs); add(copyCommand); add(runCommand); add(recheck) }
        return JPanel(BorderLayout()).apply {
            add(JPanel(BorderLayout()).apply { add(JBLabel("<html>${PrerequisiteGuide.HEADER}</html>"), BorderLayout.NORTH); add(prereqBanner, BorderLayout.SOUTH) }, BorderLayout.NORTH)
            add(JBScrollPane(prereqTable), BorderLayout.CENTER)
            // A hint can be a whole pom snippet: keep it in a bounded, scrollable box so it never pushes the table out.
            val message = JBScrollPane(prereqMessage).apply { preferredSize = JBUI.size(0, 140); border = JBUI.Borders.empty() }
            add(JPanel(BorderLayout()).apply { add(buttons, BorderLayout.NORTH); add(message, BorderLayout.CENTER) }, BorderLayout.SOUTH)
        }
    }

    private fun selectedPrerequisite(): PrerequisiteGuide.Row? {
        val guide = flow.prerequisites ?: return null
        return guide.rows.getOrNull(prereqTable.selectedRow)
    }

    /** Names the exact argv and working directory before anything runs (the wizard never runs a command unasked). */
    private fun confirmAndRun(row: PrerequisiteGuide.Row) {
        val argv = row.copyText ?: return
        val answer = Messages.showYesNoDialog(
            project,
            "Run this command?\n\n$argv\n\nin ${row.workspace.root}",
            "Install Prerequisite",
            Messages.getQuestionIcon(),
        )
        if (answer != Messages.YES) return
        inBackground("Running ${row.result.prerequisite.description}") { it.run(row) }
    }

    /** Runs [work] on the guide in a non-cancellable background task (a Run is bounded by the setup timeout), then refreshes the card on the EDT. */
    private fun inBackground(title: String, work: (PrerequisiteGuide) -> Unit) {
        val guide = flow.prerequisites ?: return
        prereqBusy = true
        updatePrerequisiteButtons()
        ProgressManager.getInstance().run(
            object : Task.Backgroundable(project, title, false) {
                override fun run(indicator: ProgressIndicator) {
                    work(guide)
                }

                override fun onFinished() {
                    prereqBusy = false
                    if (flow.prerequisites !== guide) return
                    when (flow.step) {
                        WizardFlow.Step.PREREQUISITES -> showPrerequisites()
                        WizardFlow.Step.PREVIEW -> showNotes(flow.preview as? RegenerateDiff.Result.Preview)
                        else -> Unit
                    }
                }
            },
        )
    }

    private fun showPrerequisites() {
        val guide = flow.prerequisites
        val selected = prereqTable.selectedRow
        prereqModel.fireTableDataChanged()
        if (selected >= 0 && selected < prereqModel.rowCount) prereqTable.selectionModel.setSelectionInterval(selected, selected)
        val banner = flow.prerequisiteNote ?: guide?.warning ?: guide?.let { PrerequisiteGuide.summary(it.rows) }
        prereqBanner.text = banner?.let { "<html>$it</html>" }.orEmpty()
        updatePrerequisiteButtons()
    }

    private fun updatePrerequisiteButtons() {
        val row = selectedPrerequisite()
        openDocs.isEnabled = row?.docs != null
        copyCommand.isEnabled = row?.copyText != null
        val run = row?.run
        runCommand.isVisible = run != null
        runCommand.isEnabled = run?.enabled == true && !prereqBusy
        runCommand.toolTipText = run?.disabledReason
        recheck.isEnabled = flow.prerequisites != null && !prereqBusy
        prereqMessage.text = row?.let(PrerequisiteGuide::details).orEmpty()
    }

    private fun settingsCard(): JComponent {
        val form = FormBuilder.createFormBuilder()
        if (flow.asksJobs()) {
            val jobs = JSpinner(SpinnerNumberModel(flow.jobs, 1, Int.MAX_VALUE, 1)).apply {
                addChangeListener { flow.jobs = value as Int; updateButtons() }
            }
            form.addLabeledComponent("${MutationTerms.PARALLEL_JOBS} (this machine only):", jobs)
        }
        for (row in flow.checked()) {
            form.addSeparator().addComponent(JBLabel("${row.name} (${row.root})"))
            val descriptor = row.descriptor
            if (descriptor == null) {
                form.addComponent(JBLabel("Custom adapter: describe and run are filled in by hand after Finish."))
                continue
            }
            for (q in flow.questions(row)) {
                val field = JBTextField(flow.answer(row, q.id))
                field.document.addDocumentListener(onChange { flow.setAnswer(row, q.id, field.text) })
                form.addLabeledComponent("${q.label}:", field)
            }
            flow.timeout(row)?.let { t ->
                val spinner = JSpinner(SpinnerNumberModel(t, 1, 86_400, 10))
                spinner.addChangeListener { flow.setTimeout(row, spinner.value as Int); updateButtons() }
                form.addLabeledComponent(MutationTerms.label(MutationTerms.PER_MUTANT_TIMEOUT), spinner)
            }
        }
        return JBScrollPane(form.panel)
    }

    private fun previewCard(): JComponent {
        changes.cellRenderer = com.intellij.ui.dsl.listCellRenderer.textListCellRenderer { c ->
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
        fun titled(title: String, area: JComponent) = JPanel(BorderLayout()).apply {
            add(JBLabel(title), BorderLayout.NORTH)
            add(JBScrollPane(area), BorderLayout.CENTER)
        }
        val sides = JBSplitter(false).apply {
            firstComponent = titled("Current (on disk)", before)
            secondComponent = titled("After Finish", after)
        }
        val header = JBLabel(
            "<html><b>Review the changes.</b> These files will be written when you click Finish. " +
                "Select a file to compare its current content with the new one. " +
                "Nothing is written until Finish; use Back to change your choices, Cancel to leave everything as is.</html>",
        )
        // The header promises a write, so it belongs to the diff card only, never above a refusal.
        previewBody.add(
            JPanel(BorderLayout()).apply {
                add(header, BorderLayout.NORTH)
                add(JBSplitter(true, 0.3f).apply { firstComponent = JBScrollPane(changes); secondComponent = sides }, BorderLayout.CENTER)
            },
            DIFF_CARD,
        )
        previewBody.add(
            JPanel(BorderLayout()).apply {
                border = com.intellij.util.ui.JBUI.Borders.empty(12)
                add(refusal, BorderLayout.NORTH)
            },
            REFUSED_CARD,
        )
        return JPanel(BorderLayout()).apply {
            add(previewBody, BorderLayout.CENTER)
            add(notes, BorderLayout.SOUTH)
        }
    }

    private fun showPreview() {
        val result = flow.preview
        val preview = result as? RegenerateDiff.Result.Preview
        val refused = result as? RegenerateDiff.Result.Refused
        refusal.text = refused?.let {
            "<html><body style='width:${com.intellij.util.ui.JBUI.scale(420)}px'><b>The changes can't be previewed.</b><br><br>" +
                StringUtil.escapeXmlEntities(it.message).replace("\n", "<br>") +
                "<br><br>Fix the file, then click Back and Next to check again; or Cancel.</body></html>"
        }.orEmpty()
        previewCards.show(previewBody, if (refused != null) REFUSED_CARD else DIFF_CARD)
        changes.setListData(preview?.changes.orEmpty().toTypedArray())
        if (preview != null && preview.changes.isNotEmpty()) changes.selectedIndex = 0
        showNotes(preview)
        notes.isVisible = refused == null
    }

    /** Reads the guide's rows as they are now; no process starts here. */
    private fun showNotes(preview: RegenerateDiff.Result.Preview?) {
        notes.text = (
            preview?.warnings.orEmpty() +
                preview?.manualMerges.orEmpty().map { it.note() } +
                flow.prerequisiteNotes()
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
            WizardFlow.Step.PREREQUISITES -> showPrerequisites()
        }
        cards.show(body, flow.step.name)
        updateButtons()
    }

    private fun updateButtons() {
        errors.text = ConfigGenerator.errorList(flow.errors())
        infos.text = flow.notes().takeIf { it.isNotEmpty() }?.joinToString("<br>", "<html>", "</html>").orEmpty()
        backAction.isEnabled = flow.step != WizardFlow.Step.WORKSPACES
        nextAction.isEnabled = flow.canNext()
        isOKActionEnabled = flow.canFinish()
    }

    override fun doOKAction() {
        if (!flow.canFinish()) return
        val finished = try {
            flow.finish()
        } catch (e: Exception) {
            val failure = ConfigGenerator.finishFailure(e)
            FailureDialog(project, failure.sentence, failure.details).show()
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
        private val columns = listOf(WorkspaceDetection.INCLUDE_COLUMN, "Name", "Root", "Adapter")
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

    private inner class PrerequisitesModel : AbstractTableModel() {
        private val columns: List<Pair<String, (PrerequisiteGuide.Row) -> String>> = listOf(
            "Workspace" to { r -> r.workspace.name },
            "Prerequisite" to { r -> r.result.prerequisite.description },
            "Status" to { r -> PrerequisiteGuide.statusLabel(r.result) },
            "Install" to { r -> if (r.run != null) "Run" else if (r.command.isNotEmpty()) "Copy command" else if (r.docs != null) "Docs" else "" },
        )
        private fun rows() = flow.prerequisites?.rows.orEmpty()
        override fun getRowCount() = rows().size
        override fun getColumnCount() = columns.size
        override fun getColumnName(column: Int) = columns[column].first
        override fun getValueAt(row: Int, column: Int): Any = columns[column].second(rows()[row])
    }

    companion object {
        private const val SKIPPED_ROWS = 7
        private const val DIFF_CARD = "diff"
        private const val REFUSED_CARD = "refused"
        /**
         * Opens the wizard for [project]; the descriptors come from the plugin's bundle. Called on the
         * EDT: the workspace scan runs first under a cancellable modal progress, and the dialog is built
         * here on the EDT once it returns.
         */
        fun show(project: Project) {
            val base = Path.of(project.basePath ?: return)
            val descriptors = AdapterDescriptors.bundled()
            val scan = WizardFlow.scan {
                ProgressManager.getInstance().runProcessWithProgressSynchronously<WorkspaceDetection.Detected, Exception>(
                    { WorkspaceDetection.detect(base, descriptors, base) { ProgressManager.checkCanceled() } },
                    "Scanning for workspaces…",
                    true,
                    project,
                )
            }
            WizardFlow.launch(
                scan,
                open = { detected ->
                    val flow = WizardFlow(base, descriptors, mainRoot = base, trusted = { project.isTrustedForMutationRuns() }, detected = detected)
                    WizardDialog(project, flow).show()
                },
                error = { headline, details -> FailureDialog(project, headline, details).show() },
            )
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
                val keys = CustomAdapterSkeleton.keysToFill()
                finished.workspaces.filter { it.descriptor == null }.forEach { ws ->
                    com.intellij.notification.NotificationGroupManager.getInstance().getNotificationGroup(pl.rynasiewicz.mutationtesting.MutationTerms.NOTIFICATION_GROUP_ID)
                        .createNotification("Custom adapter", CustomAdapterSkeleton.finishNotice(ws.name, keys), com.intellij.notification.NotificationType.INFORMATION)
                        .notify(project)
                }
            }
            ProgressManager.getInstance().run(
                object : Task.Backgroundable(project, "Verifying mutation testing setup", true) {
                    override fun run(indicator: ProgressIndicator) {
                        val verification = WizardVerification(CommandRunner(JavaProcessLauncher(), RunSlots(), NoLock), { project.isTrustedForMutationRuns() })
                        val report = PostFinishCheck(verification).run(base, finished)
                        // The adapter is built by now: views that listed targets before it existed must list them again.
                        project.messageBus.syncPublisher(pl.rynasiewicz.mutationtesting.console.SetupVerifiedListener.TOPIC).setupVerified()
                        com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater {
                            SetupResultDialog(project, report).show()
                        }
                    }
                },
            )
        }
    }
}

/** A failure: one plain sentence, the details behind a closed fold. */
private class FailureDialog(project: Project, private val headline: String, private val details: String) : DialogWrapper(project, false) {
    init {
        title = "Set Up Mutation Testing"
        init()
    }

    override fun createActions(): Array<Action> = arrayOf(okAction)

    override fun createCenterPanel(): JComponent {
        val fold = pl.rynasiewicz.mutationtesting.Collapsible.of("Technical details", JBScrollPane(JBTextArea(details).apply { isEditable = false; rows = 12 }), expandedByDefault = false)
        return JPanel(BorderLayout()).apply {
            add(JBLabel("<html>${com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(headline)}</html>"), BorderLayout.NORTH)
            add(fold, BorderLayout.CENTER)
            preferredSize = JBUI.size(520, 240)
        }
    }
}
