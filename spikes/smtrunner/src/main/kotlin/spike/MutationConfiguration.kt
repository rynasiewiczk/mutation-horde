package spike

import com.intellij.execution.DefaultExecutionResult
import com.intellij.execution.ExecutionResult
import com.intellij.execution.Executor
import com.intellij.execution.configurations.CommandLineState
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.SimpleConfigurationType
import com.intellij.execution.process.KillableColoredProcessHandler
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.process.ProcessTerminatedListener
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ProgramRunner
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.icons.AllIcons
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NotNullLazyValue
import com.intellij.openapi.util.io.FileUtil
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import org.jdom.Element
import javax.swing.JComponent

class MutationConfigurationType : SimpleConfigurationType(
    "MutationTestSpike", "Mutation Test (spike)", null,
    NotNullLazyValue.createValue { AllIcons.RunConfigurations.TestState.Run },
) {
    override fun createTemplateConfiguration(project: Project): RunConfiguration =
        MutationConfiguration(project, this)
}

/**
 * argv separated by `|` (spike only), launched without a shell in the project root.
 * `${eventsFile}` expands to a fresh temp file the console tails; `--only <ids>` is appended on Rerun Failed.
 */
class MutationConfiguration(project: Project, factory: ConfigurationFactory) :
    RunConfigurationBase<Any>(project, factory, "Mutation Test (spike)") {
    var argv: String = "node|../smtrunner/fake-adapter.mjs|reports/reporter-run.json|\${eventsFile}|150"

    override fun getConfigurationEditor(): SettingsEditor<out RunConfiguration> = Editor()

    override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState =
        createState(environment, emptyList())

    fun createState(environment: ExecutionEnvironment, onlyIds: List<String>): RunProfileState =
        object : CommandLineState(environment) {
            private val eventsFile = FileUtil.createTempFile("mutation-events", ".jsonl", true)

            override fun startProcess(): ProcessHandler {
                val args = argv.split('|').map { it.replace("\${eventsFile}", eventsFile.absolutePath) } +
                    (if (onlyIds.isEmpty()) emptyList() else listOf("--only", onlyIds.joinToString(",")))
                val command = GeneralCommandLine(args)
                    .withWorkDirectory(project.basePath)
                    .withCharset(Charsets.UTF_8)
                return EventsFileProcessHandler(command, eventsFile).also {
                    ProcessTerminatedListener.attach(it)
                }
            }

            override fun execute(executor: Executor, runner: ProgramRunner<*>): ExecutionResult {
                val handler = startProcess()
                val properties = MutationConsoleProperties(this@MutationConfiguration, executor)
                val console = SMTestRunnerConnectionUtil.createAndAttachConsole(
                    MutationConsoleProperties.FRAMEWORK, handler, properties,
                )
                handler.notifyTextAvailable(LEGEND, ProcessOutputTypes.SYSTEM)
                val rerun = properties.createRerunFailedTestsAction(console)!!
                rerun.setModelProvider { (console as SMTRunnerConsoleView).resultsViewer }
                return DefaultExecutionResult(console, handler, *createActions(console, handler, executor))
                    .apply { setRestartActions(rerun) }
            }
        }

    override fun readExternal(element: Element) {
        super.readExternal(element)
        element.getAttributeValue("argv")?.let { argv = it }
    }

    override fun writeExternal(element: Element) {
        super.writeExternal(element)
        element.setAttribute("argv", argv)
    }

    private companion object {
        const val LEGEND = "Mutation run: a passed node is a killed mutant (the tests caught it); " +
            "a failed node is a survivor or uncovered mutant; a timeout also passes (it counts as killed); " +
            "ignored is anything else (CompileError, RuntimeError, Ignored).\n"
    }

    private class Editor : SettingsEditor<MutationConfiguration>() {
        private val field = JBTextField()
        override fun resetEditorFrom(s: MutationConfiguration) {
            field.text = s.argv
        }

        override fun applyEditorTo(s: MutationConfiguration) {
            s.argv = field.text
        }

        override fun createEditor(): JComponent =
            FormBuilder.createFormBuilder().addLabeledComponent("argv (| separated):", field).panel
    }
}
