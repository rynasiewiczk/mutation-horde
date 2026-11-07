package pl.rynasiewicz.mutationtesting.console

import com.intellij.execution.Executor
import com.intellij.execution.testframework.actions.AbstractRerunFailedTestsAction
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestLocator
import com.intellij.execution.ui.ConsoleView
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.report.ReconciledRun
import pl.rynasiewicz.mutationtesting.report.ReportPaths
import pl.rynasiewicz.mutationtesting.runconfig.MutationRunConfiguration
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings

/** One run's console. [lastRun] is set when the run ends, so Rerun Failed works from its mutants. */
class MutationConsoleProperties(
    val configuration: MutationRunConfiguration,
    executor: Executor,
    private val locator: SMTestLocator,
    val settings: RunSettings,
    override val paths: ReportPaths,
    val capabilities: Set<Capability>,
) : SMTRunnerConsoleProperties(configuration, FRAMEWORK, executor), RelatedTestSource {
    @Volatile
    var lastRun: LastRun? = null

    override val relatedRun: ReconciledRun? get() = lastRun?.run

    init {
        isIdBasedTestTree = true
    }

    override fun getTestLocator(): SMTestLocator = locator

    override fun appendAdditionalActions(actionGroup: com.intellij.openapi.actionSystem.DefaultActionGroup, parent: javax.swing.JComponent, target: com.intellij.execution.testframework.TestConsoleProperties) {
        super.appendAdditionalActions(actionGroup, parent, target)
        com.intellij.openapi.actionSystem.ActionManager.getInstance().getAction(CopyRunPromptAction.ID)?.let(actionGroup::add)
    }

    override fun createRerunFailedTestsAction(consoleView: ConsoleView): AbstractRerunFailedTestsAction =
        MutationRerunFailedAction(consoleView, this).also { it.init(this) }

    companion object {
        const val FRAMEWORK = "MutationTestRunner"
    }
}
