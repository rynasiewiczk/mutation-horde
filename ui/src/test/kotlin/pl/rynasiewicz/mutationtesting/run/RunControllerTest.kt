package pl.rynasiewicz.mutationtesting.run

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class RunControllerTest {
    private val cmd = BashCommand("bash", "echo hi", Path.of("."))

    private class FakeLauncher : Launcher {
        val started = mutableListOf<BashCommand>()
        var listener: RunListener? = null
        var killed = 0

        override fun start(command: BashCommand, listener: RunListener): RunningProcess {
            started += command
            this.listener = listener
            return RunningProcess { killed++ }
        }
    }

    private val launcher = FakeLauncher()
    private var finishedCodes = mutableListOf<Int>()
    private val controller = RunController(launcher) { finishedCodes += it }

    @Test
    fun `starts a run`() {
        assertTrue(controller.start(cmd))
        assertTrue(controller.isRunning)
        assertEquals(listOf(cmd), launcher.started)
    }

    @Test
    fun `a second start is refused while one runs`() {
        controller.start(cmd)
        assertFalse(controller.start(cmd))
        assertEquals(1, launcher.started.size)
    }

    @Test
    fun `finishing frees the slot and triggers the callback`() {
        controller.start(cmd)
        launcher.listener!!.finished(3)
        assertFalse(controller.isRunning)
        assertEquals(listOf(3), finishedCodes)
        assertTrue(controller.start(cmd))
    }

    @Test
    fun `cancel kills the running process`() {
        controller.start(cmd)
        controller.cancel()
        assertEquals(1, launcher.killed)
    }

    @Test
    fun `cancel with nothing running is a no-op`() {
        controller.cancel()
        assertEquals(0, launcher.killed)
    }

    private class FakeNode(val name: String, val log: MutableList<String>, val kids: List<FakeNode> = emptyList()) : ProcNode {
        override fun descendants(): List<ProcNode> = kids.flatMap { listOf(it) + it.descendants() }
        override fun destroy() {
            log += name
        }
    }

    @Test
    fun `killing a tree destroys every descendant and then the root`() {
        val log = mutableListOf<String>()
        val flutter = FakeNode("flutter", log)
        val mutant = FakeNode("dart_mutant", log, listOf(flutter))
        val bash = FakeNode("bash", log, listOf(mutant))
        killTree(bash)
        assertEquals(setOf("bash", "dart_mutant", "flutter"), log.toSet())
        assertEquals("bash", log.last())
    }
}
