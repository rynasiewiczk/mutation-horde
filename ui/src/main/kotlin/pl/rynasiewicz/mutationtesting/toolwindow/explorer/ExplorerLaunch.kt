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
     * The run settings for [target]. Nothing unticked leaves `${tests}` to discovery; unticking some
     * tests passes the rest as a selection, unticking all passes the full test set unrestricted.
     */
    fun settings(workspace: String, target: String, discovery: Discovery, unticked: Set<String>): RunSettings {
        val base = RunSettings(workspace = workspace, target = target)
        if (unticked.isEmpty()) return base
        val kept = discovery.select(target).tests - unticked
        val (tests, restricted) = if (kept.isEmpty()) discovery.allTests to false else kept to true
        return base.copy(tests = tests.joinToString(RunRequest.TESTS_SEPARATOR).ifEmpty { null }, testsRestricted = restricted)
    }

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
