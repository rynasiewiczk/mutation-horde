package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/** The real process runner, driven with the JVM's own launcher so it runs on every OS. */
class InstallRunnerTest {
    private val java = ProcessHandle.current().info().command().get()

    @Test
    fun `a non-zero exit returns its code and the non-empty stderr lines`(@TempDir dir: Path) {
        val outcome = InstallRunner.process().run(listOf(java, "NoSuchMainClass"), dir, Duration.ofSeconds(60))

        outcome as InstallRunner.Outcome.Exited
        assertTrue(outcome.exitCode != 0)
        assertTrue(outcome.stderr.any { "NoSuchMainClass" in it }, outcome.stderr.toString())
        assertTrue(outcome.stderr.none { it.isEmpty() })
    }

    @Test
    fun `runs in the given working directory`(@TempDir dir: Path) {
        Files.writeString(dir.resolve("Ok.java"), "class Ok { public static void main(String[] a) {} }")

        val outcome = InstallRunner.process().run(listOf(java, "Ok.java"), dir, Duration.ofSeconds(60))

        assertEquals(InstallRunner.Outcome.Exited(0, emptyList()), outcome)
    }

    @Test
    fun `a timeout kills the process and reports timed out`(@TempDir dir: Path) {
        Files.writeString(dir.resolve("Hang.java"), "class Hang { public static void main(String[] a) throws Exception { Thread.sleep(600000); } }")
        val killed = mutableListOf<Process>()

        val outcome = InstallRunner.process(kill = { killed += it; it.destroyForcibly() })
            .run(listOf(java, "Hang.java"), dir, Duration.ofMillis(500))

        assertEquals(InstallRunner.Outcome.TimedOut, outcome)
        assertEquals(1, killed.size)
    }
}
