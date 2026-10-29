package pl.rynasiewicz.mutationtesting.runconfig

import com.intellij.execution.Executor
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationTypeBase
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.icons.AllIcons
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import org.jdom.Element
import pl.rynasiewicz.mutationtesting.console.MutationRunState
import pl.rynasiewicz.mutationtesting.config.isTrustedForMutationRuns
import pl.rynasiewicz.mutationtesting.controller.RunSlots
import java.nio.file.Path

class MutationRunConfigurationType : ConfigurationTypeBase(ID, "Mutation Test", "Runs a mutation-testing adapter on a workspace", AllIcons.RunConfigurations.TestState.Run) {
    init {
        addFactory(object : ConfigurationFactory(this) {
            override fun getId(): String = ID
            override fun createTemplateConfiguration(project: Project): RunConfiguration = MutationRunConfiguration(project, this, "Mutation Test")
        })
    }

    companion object {
        const val ID = "MutationTestRunConfiguration"
    }
}

/** The project's runs in progress, shared by every mutation run configuration. */
@Service(Service.Level.PROJECT)
class MutationRuns {
    val slots = RunSlots()
}

class MutationRunConfiguration(project: Project, factory: ConfigurationFactory, name: String) :
    RunConfigurationBase<Any>(project, factory, name) {

    var settings = RunSettings()

    val projectRoot: Path get() = Path.of(project.basePath!!)

    override fun getConfigurationEditor(): SettingsEditor<out RunConfiguration> = MutationRunEditor(project)

    override fun checkConfiguration() {
        val check = RunConfigCheck({ project.isTrustedForMutationRuns() }, { project.service<MutationRuns>().slots.isRunning(it) })
        val problems = check.check(settings, projectRoot)
        if (problems.isNotEmpty()) throw RuntimeConfigurationError(problems.joinToString("\n"))
    }

    override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState =
        MutationRunState(project, this, settings, projectRoot, project.service<MutationRuns>().slots)

    override fun readExternal(element: Element) {
        super.readExternal(element)
        settings = RunSettings.fromMap(element.attributes.filter { it.name.startsWith(PREFIX) }.associate { it.name.removePrefix(PREFIX) to it.value })
    }

    override fun writeExternal(element: Element) {
        super.writeExternal(element)
        settings.toMap().forEach { (key, value) -> element.setAttribute(PREFIX + key, value) }
    }

    private companion object {
        const val PREFIX = "mutation-"
    }
}
