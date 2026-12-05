package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.execution.Executor
import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project
import pl.rynasiewicz.mutationtesting.MutationTerms
import pl.rynasiewicz.mutationtesting.runconfig.MutationRunConfiguration
import pl.rynasiewicz.mutationtesting.runconfig.MutationRunConfigurationType
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings

/** Starts a run from the Explorer as a temporary "Mutation Test" configuration, so its results open in the Run window. */
object ExplorerLaunch {
    fun launch(
        project: Project,
        settings: RunSettings,
        execute: (RunnerAndConfigurationSettings, Executor) -> Unit = ProgramRunnerUtil::executeConfiguration,
    ) {
        val runManager = RunManager.getInstance(project)
        val factory = ConfigurationTypeUtil.findConfigurationType(MutationRunConfigurationType::class.java).configurationFactories.single()
        val configuration = runManager.createConfiguration(configName(settings), factory)
        (configuration.configuration as MutationRunConfiguration).settings = settings
        configuration.isTemporary = true
        runManager.addConfiguration(configuration)
        runManager.selectedConfiguration = configuration
        execute(configuration, DefaultRunExecutor.getRunExecutorInstance())
    }

    /** The run configuration's name: "Mutate <target>", with " (since <base>)" for a Diff run so it never reads as a full run. */
    fun configName(settings: RunSettings): String =
        NAME_PREFIX + (settings.target ?: settings.workspace) + settings.since?.let { " (since $it)" }.orEmpty()

    /** The tooltip description of a toolbar action, by its text. */
    fun description(action: String): String = DESCRIPTIONS.getValue(action)

    /** Tells the user the prompt is on the clipboard. */
    fun notifyPromptCopied(project: Project) {
        NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATION_GROUP)
            .createNotification("Prompt copied to the clipboard", NotificationType.INFORMATION)
            .notify(project)
    }

    private val DESCRIPTIONS = mapOf(
        "Run" to "Run mutation testing on the selected folder or file",
        ExplorerActions.RUN_SINCE to "Run mutation testing only on the lines changed since a base branch or commit, including uncommitted changes",
        "Run Outdated" to "Run mutation testing on every file below the selection whose inputs changed",
        "Copy as Prompt" to "Copy the selection's surviving mutants as a prompt for an AI assistant",
        "Needs Attention" to "Show only targets that are not run, outdated or have no related tests",
        "Sort by Status" to "Order targets by how urgently they need attention, then by name",
        "Refresh" to "Reload the configuration, discovery and last runs",
        "Settings" to "Open the mutation testing settings",
        "Restore Dismissed Badges" to "Show every dismissed 'Outdated: tests changed' badge again",
        MutationTerms.RERUN_WIZARD to "Run the setup wizard again; finishing it rewrites the mutation configuration files",
        ExplorerActions.CHECK_SETUP to "Check the trust, configuration and adapters and report what is missing",
    )

    private const val NOTIFICATION_GROUP = MutationTerms.NOTIFICATION_GROUP_ID
    private const val NAME_PREFIX = "Mutate "
}
