package pl.rynasiewicz.mutationtesting.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class SettingsStateTest {
    private val base = "C:/work/repo"

    @Test
    fun `application defaults`() {
        val state = AppSettingsState()
        assertEquals("""C:\Program Files\Git\bin\bash.exe""", state.gitBashPath)
        assertEquals("dart_mutant", state.dartMutantPath)
    }

    @Test
    fun `project defaults`() {
        val state = ProjectSettingsState()
        assertEquals("", state.appRoot)
        assertEquals("tool/mutation/run.sh", state.runScript)
        assertEquals("mutation-reports/runs", state.reportsDir)
        assertEquals("tool/mutation/HISTORY.md", state.historyFile)
        assertEquals(true, state.defaultRecursive)
        assertEquals("30", state.defaultSample)
        assertEquals(120, state.timeoutSecs)
    }

    @Test
    fun `appRoot defaults to mobile app under the project base path`() {
        val paths = ProjectSettingsState().resolve(base)
        assertEquals(Path.of(base, "mobile", "app"), paths.appRoot)
    }

    @Test
    fun `appRoot defaults to the project base path when the project is opened at the app`() {
        val paths = ProjectSettingsState().resolve(base) { it == Path.of(base, "tool/mutation/run.sh") }
        assertEquals(Path.of(base), paths.appRoot)
        assertEquals(Path.of(base, "tool/mutation/run.sh"), paths.runScript)
    }

    @Test
    fun `an explicit appRoot is not auto-detected`() {
        val paths = ProjectSettingsState(appRoot = "app").resolve(base) { true }
        assertEquals(Path.of(base, "app"), paths.appRoot)
    }

    @Test
    fun `relative paths resolve against appRoot`() {
        val paths = ProjectSettingsState().resolve(base)
        val appRoot = Path.of(base, "mobile", "app")
        assertEquals(appRoot.resolve("tool/mutation/run.sh"), paths.runScript)
        assertEquals(appRoot.resolve("mutation-reports/runs"), paths.reportsDir)
        assertEquals(appRoot.resolve("tool/mutation/HISTORY.md"), paths.historyFile)
    }

    @Test
    fun `a relative appRoot resolves against the project base path`() {
        val paths = ProjectSettingsState(appRoot = "app").resolve(base)
        assertEquals(Path.of(base, "app"), paths.appRoot)
    }

    @Test
    fun `absolute paths are kept`() {
        val state = ProjectSettingsState(appRoot = "D:/other/app", reportsDir = "E:/reports")
        val paths = state.resolve(base)
        assertEquals(Path.of("D:/other/app"), paths.appRoot)
        assertEquals(Path.of("E:/reports"), paths.reportsDir)
        assertEquals(Path.of("D:/other/app").resolve("tool/mutation/run.sh"), paths.runScript)
    }

    @Test
    fun `reset restores the defaults`() {
        val app = AppSettingsState(gitBashPath = "x", dartMutantPath = "y")
        val project = ProjectSettingsState(appRoot = "a", runScript = "b", timeoutSecs = 5, defaultRecursive = false)
        assertEquals(AppSettingsState(), app.reset())
        assertEquals(ProjectSettingsState(), project.reset())
    }

    @Test
    fun `missing inputs are reported per field`() {
        val paths = ProjectSettingsState().resolve(base)
        val present = setOf(paths.reportsDir.parent, paths.historyFile.parent)
        assertEquals(
            listOf(PathField.APP_ROOT to paths.appRoot, PathField.RUN_SCRIPT to paths.runScript),
            paths.missing { it in present }.map { it.field to it.path },
        )
    }

    @Test
    fun `no missing paths when all exist`() {
        assertTrue(ProjectSettingsState().resolve(base).missing { true }.isEmpty())
    }
}
