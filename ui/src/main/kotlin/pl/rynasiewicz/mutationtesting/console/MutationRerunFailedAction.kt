package pl.rynasiewicz.mutationtesting.console

import com.intellij.execution.Executor
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.testframework.actions.AbstractRerunFailedTestsAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.service
import com.intellij.openapi.module.Module
import com.intellij.openapi.ui.ComponentContainer
import pl.rynasiewicz.mutationtesting.runconfig.MutationRunConfiguration
import pl.rynasiewicz.mutationtesting.runconfig.MutationRuns
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings
import kotlin.io.path.exists

/**
 * Rerun Failed for a mutation run: enabled from the run's own mutants through [RerunPlan], not from
 * the tree's failed leaves, so `statusMap` never decides what is re-mutated.
 */
class MutationRerunFailedAction(container: ComponentContainer, private val properties: MutationConsoleProperties) :
    AbstractRerunFailedTestsAction(container) {
    val configuration: MutationRunConfiguration get() = properties.configuration

    private fun plan(): RerunPlan {
        val last = properties.lastRun ?: return RerunPlan.Disabled("the run has not finished")
        return RerunPlan.of(last, properties.capabilities) { file -> runCatching { properties.paths.resolve(file).exists() }.getOrDefault(false) }
    }

    /** The rerun's settings and the lines shown before it starts; null when there is nothing to rerun. */
    fun rerun(): Pair<RunSettings, List<String>>? = when (val plan = plan()) {
        is RerunPlan.Files -> plan.settings(properties.settings) to plan.skipped
        is RerunPlan.Mutants -> plan.settings(properties.settings) to plan.skipped
        is RerunPlan.Mutant -> plan.settings(properties.settings) to emptyList()
        is RerunPlan.Disabled -> null
    }

    override fun isActive(e: AnActionEvent): Boolean = rerun() != null

    override fun getRunProfile(environment: ExecutionEnvironment): MyRunProfile = Profile()

    /** The run profile the rerun executes, public for the action wiring test. */
    fun profile(): RunProfile = Profile()

    private inner class Profile : MyRunProfile(configuration) {
        override fun getModules(): Array<Module> = Module.EMPTY_ARRAY

        override fun getState(executor: Executor, env: ExecutionEnvironment): RunProfileState? {
            val (settings, notes) = rerun() ?: return null
            val project = configuration.project
            return MutationRunState(project, configuration, settings, configuration.projectRoot, project.service<MutationRuns>().slots, notes = notes)
        }
    }
}
