package pl.rynasiewicz.mutationtesting.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Path

class SettingsValidationTest {
    private val paths = ProjectSettingsState().resolve("C:/work/repo")

    @Test
    fun `outputs only need their parent folder`() {
        val present = setOf(paths.appRoot, paths.runScript, paths.reportsDir.parent, paths.historyFile.parent)
        assertEquals(emptyList<MissingPath>(), paths.missing { it in present })
    }

    @Test
    fun `an output with no parent folder is reported against the parent`() {
        val present = setOf(paths.appRoot, paths.runScript, paths.historyFile.parent)
        assertEquals(
            listOf(MissingPath(PathField.REPORTS_DIR, paths.reportsDir.parent)),
            paths.missing { it in present },
        )
    }

    @Test
    fun `message per path field`() {
        val p = Path.of("X")
        assertEquals("App root not found: X", MissingPath(PathField.APP_ROOT, p).message())
        assertEquals("Run script not found: X", MissingPath(PathField.RUN_SCRIPT, p).message())
        assertEquals("Reports folder's parent not found: X", MissingPath(PathField.REPORTS_DIR, p).message())
        assertEquals("History file's folder not found: X", MissingPath(PathField.HISTORY_FILE, p).message())
    }

    @Test
    fun `git bash must exist`() {
        assertEquals("Git Bash not found: B", validateGitBash("B") { false })
        assertEquals("Git Bash path is required", validateGitBash(" ") { true })
        assertNull(validateGitBash("B") { true })
    }

    @Test
    fun `dart_mutant is required but may be a bare name on PATH`() {
        assertEquals("dart_mutant path is required", validateDartMutant(""))
        assertNull(validateDartMutant("dart_mutant"))
    }

    @Test
    fun `timeout is a positive whole number of seconds`() {
        assertNull(validateTimeout("120"))
        assertEquals("Timeout must be a positive whole number of seconds", validateTimeout("0"))
        assertEquals("Timeout must be a positive whole number of seconds", validateTimeout("abc"))
    }

    @Test
    fun `sample is empty or a positive whole number`() {
        assertNull(validateSample(""))
        assertNull(validateSample("5"))
        assertEquals("Sample must be empty or a positive whole number", validateSample("-1"))
        assertEquals("Sample must be empty or a positive whole number", validateSample("x"))
    }
}
