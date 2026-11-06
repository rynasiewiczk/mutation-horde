package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.execution.Executor
import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.openapi.project.Project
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
        val configuration = runManager.createConfiguration(NAME_PREFIX + (settings.target ?: settings.workspace), factory)
        (configuration.configuration as MutationRunConfiguration).settings = settings
        configuration.isTemporary = true
        runManager.addConfiguration(configuration)
        runManager.selectedConfiguration = configuration
        execute(configuration, DefaultRunExecutor.getRunExecutorInstance())
    }

    private const val NAME_PREFIX = "Mutate "
}
