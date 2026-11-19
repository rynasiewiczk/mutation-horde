package pl.rynasiewicz.mutationtesting.runconfig

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.service
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.UIUtil
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.config.isTrustedForMutationRuns
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.JavaProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.RunContext
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import java.nio.file.Path
import javax.swing.JButton
import javax.swing.JComponent

/** Edits a [MutationRunConfiguration]; an empty field leaves the value to the config files. */
class MutationRunEditor(private val project: Project) : SettingsEditor<MutationRunConfiguration>() {
    internal val workspace = ComboBox<String>().apply { isEditable = true }
    internal val target = ComboBox<String>().apply { isEditable = true }
    private val loadTargets = JButton("Load targets")
    private val targetError = JBLabel()
    private val targetDetails = JBTextArea().apply { isEditable = false; lineWrap = true; isVisible = false }
    private val targetDetailsLink = ActionLink("Show details") { toggleTargetDetails() }.apply { isVisible = false }
    internal val tests = JBTextField()
    internal val sample = JBTextField()
    internal val nested = ComboBox(NestedChoice.entries.toTypedArray())
    internal val timeout = JBTextField()
    internal val jobs = JBTextField()
    private val testsLabel = JBLabel(RunEditorLabels.TESTS)
    private val sampleLabel = JBLabel(RunEditorLabels.SAMPLE)
    private val nestedLabel = JBLabel(RunEditorLabels.NESTED)
    private val testsComment = comment(RunEditorComments.TESTS)
    private val sampleComment = comment(RunEditorComments.SAMPLE)
    private val nestedComment = comment(RunEditorComments.NESTED)
    private val workspaceComment = comment(RunEditorComments.WORKSPACE)
    private val targetComment = comment(RunEditorComments.TARGET)
    private val timeoutComment = comment(RunEditorComments.TIMEOUT)
    private val jobsComment = comment(RunEditorComments.JOBS)
    private val timeoutLabel = JBLabel(RunEditorLabels.TIMEOUT)
    private val jobsLabel = JBLabel(RunEditorLabels.JOBS)
    private val inPlaceNotice = JBLabel("This tool rewrites source files during the run, so only one run per workspace can go at a time.", com.intellij.icons.AllIcons.General.Warning, javax.swing.SwingConstants.LEFT)

    /** Read-only: the base of a Diff run is chosen in the Explorer's prompt, and Apply must not drop it. */
    private val sinceNotice = JBLabel().apply { isVisible = false }

    private val root: Path get() = Path.of(project.basePath!!)
    private val configError = JBLabel()
    private val config = EditorConfigCache { ConfigLoader.load(root, emptyList()) }

    /** Bumped per reset, so a slow load from an earlier reset never overwrites a newer one. */
    private var generation = 0

    private val panel: JComponent = FormBuilder.createFormBuilder()
        .addComponent(sinceNotice)
        .addLabeledComponent(RunEditorLabels.WORKSPACE, workspace)
        .addComponentToRightColumn(workspaceComment)
        .addComponentToRightColumn(configError)
        .addLabeledComponent(RunEditorLabels.TARGET, target)
        .addComponentToRightColumn(targetComment)
        .addComponentToRightColumn(loadTargets)
        .addComponentToRightColumn(targetError)
        .addComponentToRightColumn(targetDetailsLink)
        .addComponentToRightColumn(targetDetails)
        .addLabeledComponent(testsLabel, tests)
        .addComponentToRightColumn(testsComment)
        .addLabeledComponent(sampleLabel, sample)
        .addComponentToRightColumn(sampleComment)
        .addLabeledComponent(nestedLabel, nested)
        .addComponentToRightColumn(nestedComment)
        .addLabeledComponent(timeoutLabel, timeout)
        .addComponentToRightColumn(timeoutComment)
        .addLabeledComponent(jobsLabel, jobs)
        .addComponentToRightColumn(jobsComment)
        .addComponent(inPlaceNotice)
        .panel

    init {
        workspace.addActionListener { applyGates() }
        loadTargets.addActionListener { loadTargetChoices() }
    }

    override fun createEditor(): JComponent = panel

    override fun resetEditorFrom(configuration: MutationRunConfiguration) {
        val s = configuration.settings
        sinceNotice.text = s.since?.let { "Diff run: mutates lines changed since $it" }.orEmpty()
        sinceNotice.isVisible = s.since != null
        workspace.removeAllItems()
        listOfNotNull(s.workspace).forEach(workspace::addItem)
        workspace.selectedItem = s.workspace
        configError.text = LOADING
        val current = ++generation
        ApplicationManager.getApplication().executeOnPooledThread {
            config.reload()
            ApplicationManager.getApplication().invokeLater({
                if (current == generation) showLoadedWorkspaces()
            }, ModalityState.any())
        }
        target.selectedItem = s.target.orEmpty()
        tests.text = s.tests.orEmpty()
        sample.text = s.sample?.toString().orEmpty()
        nested.selectedItem = NestedChoice.of(s.nested)
        timeout.text = s.timeout?.toString().orEmpty()
        jobs.text = s.jobs?.toString().orEmpty()
        applyGates()
    }

    override fun applyEditorTo(configuration: MutationRunConfiguration) {
        // What the form does not show (subset, restricted, audit, mutants, since) stays as the configuration holds it.
        configuration.settings = configuration.settings.copy(
            workspace = (workspace.selectedItem as? String)?.ifBlank { null },
            target = (target.editor.item as? String ?: target.selectedItem as? String)?.ifBlank { null },
            tests = tests.text.ifBlank { null },
            sample = sample.text.trim().toIntOrNull(),
            nested = (nested.selectedItem as? NestedChoice)?.stored,
            timeout = timeout.text.trim().toIntOrNull(),
            jobs = jobs.text.trim().toIntOrNull(),
        )
    }

    private fun showLoadedWorkspaces() {
        val chosen = workspace.selectedItem as? String
        workspace.removeAllItems()
        (config.workspaceNames + listOfNotNull(chosen)).distinct().forEach(workspace::addItem)
        workspace.selectedItem = chosen
        configError.text = config.error.orEmpty()
        applyGates()
    }

    private fun selectedWorkspace(): Workspace? {
        val name = workspace.selectedItem as? String ?: return null
        return config.workspace(name)
    }

    private companion object {
        const val LOADING = "Loading…"
    }

    private fun applyGates() {
        val gates = selectedWorkspace()?.let(Gates::of)
        // A control stays visible while it holds a value, so checkConfiguration can name the conflict.
        show(sampleLabel, sample, gates?.sample == true || sample.text.isNotBlank(), sampleComment)
        show(nestedLabel, nested, NestedChoice.visible(gates?.nested == true, nested.selectedItem as? NestedChoice), nestedComment)
        show(testsLabel, tests, gates?.tests == true || tests.text.isNotBlank(), testsComment)
        show(timeoutLabel, timeout, gates?.timeout == true || timeout.text.isNotBlank(), timeoutComment)
        show(jobsLabel, jobs, gates?.jobs == true || jobs.text.isNotBlank(), jobsComment)
        inPlaceNotice.isVisible = gates?.inPlaceNotice == true
    }

    private fun show(label: JComponent, field: JComponent, visible: Boolean, comment: JComponent? = null) {
        label.isVisible = visible
        field.isVisible = visible
        comment?.isVisible = visible
    }

    private fun comment(text: String) = JBLabel(text).apply {
        componentStyle = UIUtil.ComponentStyle.SMALL
        foreground = UIUtil.getContextHelpForeground()
    }

    private fun toggleTargetDetails() {
        targetDetails.isVisible = !targetDetails.isVisible
        targetDetailsLink.text = if (targetDetails.isVisible) "Hide details" else "Show details"
    }

    private fun loadTargetChoices() {
        val selected = selectedWorkspace() ?: return
        ApplicationManager.getApplication().executeOnPooledThread {
            val workspaceRoot = RunRequest.workspaceRoot(root, selected)
            val runner = CommandRunner(JavaProcessLauncher(), project.service<MutationRuns>().slots, NoLock)
            val choices = TargetChoices.of(
                selected,
                { project.isTrustedForMutationRuns() },
                { runner.listTargets(selected, RunContext(workspaceRoot, emptyMap(), System::getenv), Silent) },
                { DefaultDiscovery.discover(selected, workspaceRoot) },
            )
            ApplicationManager.getApplication().invokeLater({
                val typed = target.editor.item
                target.removeAllItems()
                choices.targets.forEach(target::addItem)
                target.selectedItem = typed
                targetError.text = choices.error.orEmpty()
                targetDetails.text = choices.details.orEmpty()
                targetDetails.isVisible = false
                targetDetailsLink.text = "Show details"
                targetDetailsLink.isVisible = !choices.details.isNullOrEmpty()
            }, ModalityState.any())
        }
    }
}
