package pl.rynasiewicz.mutationtesting.console

import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.controller.FileMutant
import pl.rynasiewicz.mutationtesting.controller.MutantResult
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutantState
import pl.rynasiewicz.mutationtesting.report.ReconciledRun
import pl.rynasiewicz.mutationtesting.report.ReportPaths
import pl.rynasiewicz.mutationtesting.report.RunMutant
import pl.rynasiewicz.mutationtesting.runconfig.MutationRunConfiguration
import pl.rynasiewicz.mutationtesting.runconfig.MutationRunConfigurationType
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings
import java.nio.file.Files
import java.nio.file.Path

class RerunFailedActionPlatformTest : BasePlatformTestCase() {
    private lateinit var root: Path

    override fun setUp() {
        super.setUp()
        root = Files.createTempDirectory("mutation-rerun").toRealPath()
        Files.createDirectories(root.resolve("lib"))
        Files.writeString(root.resolve("lib/a.dart"), "x")
    }

    override fun tearDown() {
        try {
            root.toFile().deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    private fun mutant(id: String, file: String, status: String) =
        RunMutant(FileMutant(file, MutantResult.fromJson(ProtocolFixtures.mutant(id, 1, status))), MutantState.REPORTED)

    private fun action(capabilities: Set<Capability>, last: LastRun?): MutationRerunFailedAction {
        val type = MutationRunConfigurationType()
        val configuration = MutationRunConfiguration(project, type.configurationFactories.single(), "m")
        configuration.settings = RunSettings(workspace = "app", target = "lib", sample = 3)
        val properties = MutationConsoleProperties(
            configuration, DefaultRunExecutor.getRunExecutorInstance(), MutantLocator(ReportPaths(root, null)),
            configuration.settings, ReportPaths(root, null), RerunCapabilities(capabilities, idsInArgv = true),
        )
        properties.lastRun = last
        val container = TextConsoleBuilderFactory.getInstance().createBuilder(project).console.also { Disposer.register(testRootDisposable, it) }
        return properties.createRerunFailedTestsAction(container) as MutationRerunFailedAction
    }

    private fun event() = AnActionEvent.createEvent(SimpleDataContext.getProjectContext(project), null, "test", ActionUiKind.NONE, null)

    private val run = ReconciledRun(
        listOf(mutant("1", "lib/a.dart", "Survived"), mutant("2", "lib/gone.dart", "NoCoverage"), mutant("3", "lib/a.dart", "Killed")),
        partial = false, sampled = false, lost = 0, added = 0, changed = 0,
    )

    fun `test the action reruns the survivor files as one subset run and reports a deleted file`() {
        val action = action(setOf(Capability.FILE_TARGET), LastRun(run, invalid = false))
        assertTrue(action.isActive(event()))
        val (settings, notes) = action.rerun()!!
        assertEquals(RunSettings(workspace = "app", target = "lib/a.dart", subset = true), settings)
        assertTrue(notes.single().contains("lib/gone.dart"))
    }

    fun `test with mutantTarget and stableIds the action passes the ids`() {
        val action = action(setOf(Capability.MUTANT_TARGET, Capability.STABLE_IDS), LastRun(run, invalid = false))
        assertEquals("1", action.rerun()!!.first.mutants)
    }

    fun `test the action is disabled before a result, after an invalid run, or with nothing undetected`() {
        assertFalse(action(emptySet(), null).isActive(event()))
        assertFalse(action(emptySet(), LastRun(run, invalid = true)).isActive(event()))
        assertFalse(action(emptySet(), LastRun(run.copy(mutants = run.mutants.takeLast(1)), invalid = false)).isActive(event()))
    }

    fun `test the rerun profile runs a mutation state for the rerun settings`() {
        val action = action(setOf(Capability.FILE_TARGET), LastRun(run, invalid = false))
        val environment = ExecutionEnvironmentBuilder.create(project, DefaultRunExecutor.getRunExecutorInstance(), action.configuration).build()
        val profile = action.profile()
        assertNotNull(profile.getState(DefaultRunExecutor.getRunExecutorInstance(), environment) as? MutationRunState)
    }

    fun `test the run result registers Rerun Failed as its restart action`() {
        val action = action(setOf(Capability.FILE_TARGET), LastRun(run, invalid = false))
        val properties = action.properties
        val console = TextConsoleBuilderFactory.getInstance().createBuilder(project).console.also { Disposer.register(testRootDisposable, it) }
        val handler = com.intellij.execution.process.NopProcessHandler()
        val result = MutationRunState.result(console, handler, properties)
        assertTrue(result.restartActions.single() is MutationRerunFailedAction)
    }
}
