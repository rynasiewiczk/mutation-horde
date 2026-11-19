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
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.runconfig.MutationRunConfiguration
import pl.rynasiewicz.mutationtesting.runconfig.MutationRunConfigurationType
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings

/** Starts a run from the Explorer as a temporary "Mutation Test" configuration, so its results open in the Run window. */
object ExplorerLaunch {
    /**
     * The run settings for [target], or null when no test would run (no related test, or all unticked).
     * Nothing unticked leaves `${tests}` to discovery; unticking some passes the rest as a selection.
     */
    fun settings(workspace: String, target: String, discovery: Discovery, unticked: Set<String>): RunSettings? {
        val kept = discovery.select(target).tests - unticked
        if (kept.isEmpty()) return null
        val base = RunSettings(workspace = workspace, target = target)
        if (unticked.isEmpty()) return base
        return base.copy(tests = kept.joinToString(RunRequest.TESTS_SEPARATOR), testsRestricted = true)
    }

    /** One run of every file below [nodes] that needs one; null when nothing does. */
    fun staleSettings(workspace: String, nodes: List<ExplorerNode>): RunSettings? =
        ExplorerBadges.staleTargets(nodes)?.let { RunSettings(workspace = workspace, target = it) }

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

    /** What the Run action can see: whether a target is selected, its related tests, and those still ticked. */
    data class RunState(val selected: Boolean, val relatedTests: Int, val keptTests: Int)

    /** Why Run is disabled for [state], as a sentence naming what to do; null when Run is available. */
    fun disabledReason(state: RunState): String? = when {
        !state.selected -> "Select a folder or file to run"
        state.relatedTests == 0 -> "The selection has no related tests; add a test that covers it, then Refresh"
        state.keptTests == 0 -> "Tick at least one related test to run"
        else -> null
    }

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
    )

    private const val NOTIFICATION_GROUP = MutationTerms.NOTIFICATION_GROUP_ID
    private const val NAME_PREFIX = "Mutate "
}
