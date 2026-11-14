package pl.rynasiewicz.mutationtesting.console

import pl.rynasiewicz.mutationtesting.MutationTerms
import com.intellij.execution.Executor
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.icons.AllIcons
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.testframework.actions.AbstractRerunFailedTestsAction
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestLocator
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.execution.ui.RunContentManager
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.report.ReconciledRun
import pl.rynasiewicz.mutationtesting.report.ReportPaths
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.ExplorerPrompt
import java.nio.file.Path
import javax.swing.Icon

/** What an opened report's console runs as: nothing, since the report is already a result. */
class OpenedReportProfile(private val name: String) : RunProfile {
    override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState? = null

    override fun getName(): String = name

    override fun getIcon(): Icon = AllIcons.RunConfigurations.TestState.Run
}

/** A report opened from file: no run configuration behind it, so Rerun Failed is disabled. */
class OpenedReportConsoleProperties(
    project: Project,
    executor: Executor,
    private val locator: SMTestLocator,
    name: String = "",
    override val relatedRun: ReconciledRun? = null,
    override val paths: ReportPaths = ReportPaths(Path.of(project.basePath!!), null),
) : SMTRunnerConsoleProperties(project, OpenedReportProfile(name), MutationConsoleProperties.FRAMEWORK, executor), RelatedTestSource {
    init {
        isIdBasedTestTree = true
    }

    override fun getTestLocator(): SMTestLocator = locator

    override fun createRerunFailedTestsAction(consoleView: ConsoleView): AbstractRerunFailedTestsAction? = null
}

/** Tools | Open Mutation Report...: picks a report and a workspace and shows the report in a Run window tab. */
class OpenReportAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val projectRoot = Path.of(project.basePath!!)
        val workspaces = ConfigLoader.load(projectRoot, emptyList()).config?.workspaces.orEmpty()
        if (workspaces.isEmpty()) return notify(project, "No workspace is configured to open the report in")
        val file = FileChooser.chooseFile(FileChooserDescriptorFactory.createSingleFileDescriptor(), project, null)?.toNioPath() ?: return
        val names = workspaces.map { it.name!! }.toTypedArray()
        val index = if (names.size == 1) 0 else Messages.showChooseDialog(project, "Workspace the report's paths are relative to", TITLE, null, names, names.first())
        val workspace = workspaces.getOrNull(index) ?: return
        val workspaceRoot = RunRequest.workspaceRoot(projectRoot, workspace)
        open(project, file, workspace, workspaceRoot) { show(project, "${file.fileName} (${workspace.name})", it) }
    }

    companion object {
        private const val TITLE = "Open Mutation Report"
        private const val GROUP = MutationTerms.NOTIFICATION_GROUP_ID

        fun open(project: Project, file: Path, workspace: Workspace, workspaceRoot: Path, show: (OpenedReport.Opened) -> Unit) {
            ExplorerPrompt.reportMissing(file)?.let { return notify(project, it) }
            when (val result = OpenReport.open(file, workspace, workspaceRoot)) {
                is OpenedReport.Rejected -> notify(project, result.reason)
                is OpenedReport.Opened -> show(result)
            }
        }

        private fun notify(project: Project, message: String) =
            NotificationGroupManager.getInstance().getNotificationGroup(GROUP).createNotification(TITLE, message, NotificationType.ERROR).notify(project)

        /** Shows [opened] in a Run window tab titled [name]; nothing is stored or learned. */
        fun show(project: Project, name: String, opened: OpenedReport.Opened) {
            val executor = DefaultRunExecutor.getRunExecutorInstance()
            val properties = OpenedReportConsoleProperties(project, executor, MutantLocator(opened.paths), name, opened.run, opened.paths)
            val handler = MutationProcessHandler { h, _ -> opened.events.flatMap(ServiceMessages::lines).forEach(h::line) }
            val console = SMTestRunnerConnectionUtil.createAndAttachConsole(MutationConsoleProperties.FRAMEWORK, handler, properties)
            val descriptor = RunContentDescriptor(console, handler, console.component, name)
            RunContentManager.getInstance(project).showRunContent(executor, descriptor)
            handler.startNotify()
        }
    }
}
