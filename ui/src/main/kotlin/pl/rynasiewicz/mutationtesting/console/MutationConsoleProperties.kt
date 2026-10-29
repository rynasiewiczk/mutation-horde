package pl.rynasiewicz.mutationtesting.console

import com.intellij.execution.Executor
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestLocator

class MutationConsoleProperties(config: RunConfiguration, executor: Executor, private val locator: SMTestLocator) :
    SMTRunnerConsoleProperties(config, FRAMEWORK, executor) {
    init {
        isIdBasedTestTree = true
    }

    override fun getTestLocator(): SMTestLocator = locator

    companion object {
        const val FRAMEWORK = "MutationTestRunner"
    }
}
