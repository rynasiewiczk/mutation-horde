package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.runconfig.NoLock
import java.io.IOException
import java.nio.file.Path

class CommandRunnerStartFailureTest {
    @TempDir
    lateinit var root: Path

    private class ThrowingLauncher(private val failure: () -> IOException) : ProcessLauncher {
        override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess = throw failure()
        override fun start(argv: List<String>, env: Map<String, String>, remove: Set<String>, workingDir: Path): AdapterProcess = throw failure()
    }

    private fun workspace(listTargets: List<String>) = Workspace(name = "app", adapter = Adapter(run = listOf("run"), listTargets = listTargets))

    private fun context() = RunContext(workspaceRoot = root, variables = emptyMap(), env = { if (it == "TOOL") "secret-tool" else null })

    private fun listTargets(argv: List<String>, failure: () -> IOException = { IOException("error=2, No such file") }): CaptureOutcome =
        CommandRunner(ThrowingLauncher(failure), RunSlots(), NoLock).listTargets(workspace(argv), context(), RecordingObserver())

    @Test
    fun `a missing program is a typed start failure carrying argv0 and the cause`() {
        val problem = listTargets(listOf("mvnw", "-q")) as CaptureOutcome.ConfigProblem
        assertEquals(StartFailure("mvnw", "error=2, No such file"), problem.startFailure)
    }

    @Test
    fun `the console message text is unchanged`() {
        val problem = listTargets(listOf("mvnw", "-q")) as CaptureOutcome.ConfigProblem
        assertEquals("could not start mvnw -q: error=2, No such file", problem.message)
    }

    @Test
    fun `a program path with spaces stays one value`() {
        val problem = listTargets(listOf("C:/Program Files/tool/run.exe", "-q")) as CaptureOutcome.ConfigProblem
        assertEquals("C:/Program Files/tool/run.exe", problem.startFailure!!.program)
    }

    @Test
    fun `an env expansion in argv0 never leaks into the typed value or the message`() {
        val problem = listTargets(listOf("\${env:TOOL}", "-q")) as CaptureOutcome.ConfigProblem
        assertEquals("\${env:TOOL}", problem.startFailure!!.program)
        assertFalse("secret-tool" in problem.message)
        assertFalse("secret-tool" in problem.startFailure!!.cause.orEmpty())
    }

    @Test
    fun `an IOException without a message has no cause and keeps today's console text`() {
        val problem = listTargets(listOf("mvnw")) { IOException() } as CaptureOutcome.ConfigProblem
        assertEquals(StartFailure("mvnw", null), problem.startFailure)
        assertEquals("could not start mvnw: null", problem.message)
    }

    @Test
    fun `a config problem that is not a start failure has no typed failure`() {
        val problem = listTargets(emptyList()) as CaptureOutcome.ConfigProblem
        assertNull(problem.startFailure)
    }

    @Test
    fun `a prepare command that cannot start gives the same console text`() {
        val ws = Workspace(name = "app", adapter = Adapter(prepare = listOf("prep", "-q"), run = listOf("run")))
        val runner = CommandRunner(ThrowingLauncher { IOException("error=2") }, RunSlots(), NoLock)
        val outcome = runner.run(ws, context(), RecordingObserver()).outcome as RunOutcome.ConfigProblem
        assertEquals("could not start prep -q: error=2", outcome.message)
    }

    @Test
    fun `a prepare command whose IOException has no message prints null as before`() {
        val ws = Workspace(name = "app", adapter = Adapter(prepare = listOf("prep"), run = listOf("run")))
        val runner = CommandRunner(ThrowingLauncher { IOException() }, RunSlots(), NoLock)
        val outcome = runner.run(ws, context(), RecordingObserver()).outcome as RunOutcome.ConfigProblem
        assertEquals("could not start prep: null", outcome.message)
    }
}
