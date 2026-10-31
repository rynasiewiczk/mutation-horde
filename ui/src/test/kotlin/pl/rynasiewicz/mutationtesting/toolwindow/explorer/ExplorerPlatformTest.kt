package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.execution.Executor
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import pl.rynasiewicz.mutationtesting.console.RunStoredListener
import pl.rynasiewicz.mutationtesting.runconfig.MutationRunConfiguration
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings

class ExplorerPlatformTest : BasePlatformTestCase() {
    fun `test launching creates a mutation run configuration and runs it in the Run window`() {
        var launched: Pair<RunnerAndConfigurationSettings, Executor>? = null
        val settings = RunSettings(workspace = "app", target = "lib/a.dart")
        ExplorerLaunch.launch(project, settings) { s, e -> launched = s to e }

        val (configuration, executor) = launched!!
        assertEquals(DefaultRunExecutor.EXECUTOR_ID, executor.id)
        assertEquals(settings, (configuration.configuration as MutationRunConfiguration).settings)
        assertTrue(configuration in RunManager.getInstance(project).allSettings)
    }

    fun `test a stored run refreshes the model`() {
        var loads = 0
        val state = ExplorerState { loads++; emptyList() }
        val parent = Disposer.newDisposable()
        try {
            state.connect(project, parent)
            val before = loads
            project.messageBus.syncPublisher(RunStoredListener.TOPIC).runStored("app")
            assertEquals(before + 1, loads)
        } finally {
            Disposer.dispose(parent)
        }
    }
}
