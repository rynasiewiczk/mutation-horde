package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Concurrency
import pl.rynasiewicz.mutationtesting.config.Timeouts
import pl.rynasiewicz.mutationtesting.config.Workspace
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** Real processes: an orphaned test process once kept a native DLL locked for every later run. */
class ProcessTreeRealTest {
    @TempDir
    lateinit var root: Path

    private val noLock = object : EditorLock {
        override fun lock(files: List<Path>) {}
        override fun unlock(files: List<Path>) {}
    }

    private fun workspace(listTargets: List<String>) = Workspace(
        name = "app",
        adapter = Adapter(listTargets = listTargets, run = listOf("run")),
        timeouts = Timeouts(listTargets = 2),
        concurrency = Concurrency(parallelRuns = 1),
    )

    private fun list(argv: List<String>) = CommandRunner(JavaProcessLauncher(), RunSlots(), noLock)
        .listTargets(workspace(argv), RunContext(root, emptyMap(), { null }), RecordingObserver())

    /** The process whose pid [file] holds; null once it has ended. */
    private fun pidIn(file: Path): ProcessHandle? = ProcessHandle.of(Files.readString(file).trim().toLong()).orElse(null)

    private fun ended(handle: ProcessHandle?) = handle == null || runCatching { handle.onExit().get(10, TimeUnit.SECONDS) }.isSuccess

    @Test
    fun `a timed-out adapter leaves no live child behind`() {
        val pidFile = root.resolve("child.pid")
        assertInstanceOf(CaptureOutcome.TimedOut::class.java, list(TreeSpawner.argv("spawn", pidFile.toString())))
        val child = pidIn(pidFile)
        assertTrue(ended(child), "child ${child?.pid()} still alive")
    }

    @Test
    fun `a normal exit leaves unrelated processes alone`() {
        val outsider = ProcessBuilder(TreeSpawner.argv("sleep")).start()
        try {
            val pidFile = root.resolve("child.pid")
            list(TreeSpawner.argv("exit", pidFile.toString()))
            assertTrue(outsider.isAlive)
            pidIn(pidFile)?.destroyForcibly()
        } finally {
            outsider.destroyForcibly()
        }
    }
}
