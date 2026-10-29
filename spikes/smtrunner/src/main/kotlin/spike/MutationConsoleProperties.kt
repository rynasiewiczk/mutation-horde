package spike

import com.intellij.execution.Executor
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.testframework.actions.AbstractRerunFailedTestsAction
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.testframework.TestConsoleProperties
import com.intellij.execution.testframework.sm.SMCustomMessagesParsing
import com.intellij.execution.testframework.sm.runner.OutputToGeneralTestEventsConverter
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestLocator

class MutationConsoleProperties(config: RunConfiguration, executor: Executor) :
    SMTRunnerConsoleProperties(config, FRAMEWORK, executor), SMCustomMessagesParsing {

    init {
        isIdBasedTestTree = true
    }

    override fun createRerunFailedTestsAction(consoleView: ConsoleView): AbstractRerunFailedTestsAction =
        RerunFailedMutantsAction(consoleView).also { it.init(this) }

    override fun getTestLocator(): SMTestLocator = MutantLocator

    override fun createTestEventsConverter(
        testFrameworkName: String,
        consoleProperties: TestConsoleProperties,
    ): OutputToGeneralTestEventsConverter = EventsConverter(testFrameworkName, consoleProperties)

    companion object {
        const val FRAMEWORK = "MutationTestRunner"
    }
}
