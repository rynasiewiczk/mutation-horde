package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.controller.Fingerprint
import java.nio.file.Files
import java.nio.file.Path

/**
 * The `validation/dart` fixture's hand-written config loads as the controller sees it. Whether the wizard
 * writes the same file is WizardEquivalenceTest's job.
 */
class DartFixtureConfigTest {
    @TempDir
    lateinit var scratch: Path

    /** `validation/dart`, passed by the Gradle test task so the test does not depend on its working directory. */
    private val fixture: Path = Path.of(
        checkNotNull(System.getProperty("mutation.dartFixtureDir")) { "system property mutation.dartFixtureDir not set by the test task" },
    ).toAbsolutePath().normalize()

    private val committed = fixture.resolve(ConfigFiles.COMMITTED)

    private fun tree(): JsonNode = ConfigJson.read(Files.readString(committed))

    private fun committedOnly(): Path = scratch.also { Files.copy(committed, it.resolve(ConfigFiles.COMMITTED)) }

    private fun workspace(): Workspace = ConfigLoader.load(committedOnly(), emptyList()).config!!.workspaces!!.single()

    @Test
    fun `the committed file validates on its own`() {
        assertEquals(emptyList<LocatedError>(), ConfigLoader.load(committedOnly(), emptyList()).errors)
    }

    @Test
    fun `the committed file validates with the wizard's local file`() {
        val dir = committedOnly()
        Files.copy(fixture.resolve("wizard-local.json"), dir.resolve(ConfigFiles.LOCAL))

        val loaded = ConfigLoader.load(dir, emptyList())

        assertEquals(emptyList<LocatedError>(), loaded.errors)
        assertEquals(1, loaded.config!!.workspaces!!.single().defaults!!.jobs)
    }

    @Test
    fun `the machine-specific local file is gitignored and the committed one is not`() {
        val ignored = Files.readAllLines(fixture.resolve(".gitignore")).map { it.trim() }

        assertTrue(ConfigFiles.LOCAL in ignored, ignored.toString())
        assertFalse(ConfigFiles.COMMITTED in ignored, ignored.toString())
    }

    @Test
    fun `the committed windows override holds only the executable`() {
        assertEquals(listOf("executable"), tree().at("/workspaces/0/adapter/windows").fieldNames().asSequence().toList())
    }

    @Test
    fun `the run argv fingerprint is the same on Windows and Unix`() {
        val workspace = workspace()
        val fingerprints = listOf(Os.WINDOWS, Os.LINUX).map { os ->
            Fingerprint.of(workspace, fixture, emptyMap(), 1, os).keys.getValue(Fingerprint.RUN_ARGV)
        }

        assertEquals(1, fingerprints.distinct().size, fingerprints.toString())
    }
}
