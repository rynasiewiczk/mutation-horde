package pl.rynasiewicz.mutationtesting.run

import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.LocatedError
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class GuardedLauncherTest {
    private class RecordingLauncher : CommandLauncher {
        val launched = mutableListOf<List<String>>()
        override fun launch(argv: List<String>, env: Map<String, String>, workingDir: Path) {
            launched += argv
        }
    }

    private val delegate = RecordingLauncher()
    private val notices = mutableListOf<String>()
    private var trusted = false
    private var errors = emptyList<LocatedError>()

    private val guarded = GuardedLauncher(delegate, isTrusted = { trusted }, configErrors = { errors }, notify = { notices += it })

    private fun launchEach(): List<Boolean> =
        listOf("prepare", "listTargets", "run", "cleanup").map { guarded.launch(listOf(it), emptyMap(), Path.of(".")) }

    @Test
    fun `an untrusted project starts no process and says why`() {
        assertEquals(listOf(false, false, false, false), launchEach())
        assertEquals(emptyList<List<String>>(), delegate.launched)
        assertEquals(List(4) { ExecutionPolicy.refusal(ExecutionPolicy.Reason.RUN) }, notices)
    }

    @Test
    fun `once trusted the same commands run`() {
        launchEach()
        trusted = true
        assertEquals(listOf(true, true, true, true), launchEach())
        assertEquals(listOf(listOf("prepare"), listOf("listTargets"), listOf("run"), listOf("cleanup")), delegate.launched)
    }

    @Test
    fun `an invalid config starts nothing even when trusted`() {
        trusted = true
        errors = listOf(LocatedError("/configVersion", "bad", null))
        assertFalse(guarded.launch(listOf("run"), emptyMap(), Path.of(".")))
        assertEquals(emptyList<List<String>>(), delegate.launched)
        assertEquals("The mutation config has errors: bad", notices.single())
    }

    @Test
    fun `the config still loads and validates while untrusted`() {
        val result = ConfigLoader.load(Path.of("does-not-exist"), extraLayers = emptyList())
        assertFalse(result.errors.isEmpty())
    }
}
