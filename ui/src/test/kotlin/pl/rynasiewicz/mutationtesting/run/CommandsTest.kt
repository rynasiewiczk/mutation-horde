package pl.rynasiewicz.mutationtesting.run

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import pl.rynasiewicz.mutationtesting.settings.AppSettingsState
import pl.rynasiewicz.mutationtesting.settings.ProjectSettingsState
import java.nio.file.Path

class CommandsTest {
    private val proj = ProjectSettingsState(appRoot = """C:\My Repo\mobile\app""", timeoutSecs = 90)
    private val commands = Commands(AppSettingsState(), proj.resolve("C:/ignored"), proj.timeoutSecs)

    private val outputs = "--history '/c/My Repo/mobile/app/tool/mutation/HISTORY.md'" +
        " --reports-dir '/c/My Repo/mobile/app/mutation-reports/runs'"

    @Test
    fun `runs through git bash in the app root`() {
        val c = commands.treeLoad()
        assertEquals("""C:\Program Files\Git\bin\bash.exe""", c.exe)
        assertEquals("-c", c.args[0])
        assertEquals(Path.of("""C:\My Repo\mobile\app"""), c.workDir)
    }

    @Test
    fun `tree load passes history and reports dir`() {
        assertEquals("dart run tool/mutation/tree.dart $outputs", commands.treeLoad().script)
    }

    @Test
    fun `mutation run nested with sample and tests`() {
        assertEquals(
            "'/c/My Repo/mobile/app/tool/mutation/run.sh' path 'lib/comparison'" +
                " --tests 'test/a_test.dart;test/b c_test.dart' $outputs --timeout 90 -- --sample 2",
            commands.mutationRun("lib/comparison", recursive = true, sample = 2,
                tests = listOf("test/a_test.dart", "test/b c_test.dart")).script,
        )
    }

    @Test
    fun `mutation run own files only without sample`() {
        assertEquals(
            "'/c/My Repo/mobile/app/tool/mutation/run.sh' path 'lib' --no-recursive" +
                " --tests 'test/a_test.dart' $outputs --timeout 90",
            commands.mutationRun("lib", recursive = false, sample = null, tests = listOf("test/a_test.dart")).script,
        )
    }

    @Test
    fun `mutation run needs at least one test`() {
        assertThrows<IllegalArgumentException> { commands.mutationRun("lib", true, null, emptyList()) }
    }

    @Test
    fun `plain test run`() {
        assertEquals(
            "flutter test 'test/a_test.dart' 'test/it'\\''s_test.dart'",
            commands.testRun(listOf("test/a_test.dart", "test/it's_test.dart")).script,
        )
    }

    @Test
    fun `plain test run writes a json report when asked`() {
        assertEquals(
            "flutter test --file-reporter 'json:C:/My Repo/x/r.json' 'test/a_test.dart'",
            commands.testRun(listOf("test/a_test.dart"), Path.of("""C:\My Repo/x/r.json""")).script,
        )
    }

    @Test
    fun `a dart_mutant path puts its folder first on PATH`() {
        val c = Commands(AppSettingsState(dartMutantPath = """D:\tools\dart_mutant.exe"""), proj.resolve(""), 120)
        assertEquals(
            "PATH='/d/tools':\"\$PATH\" '/c/My Repo/mobile/app/tool/mutation/run.sh'",
            c.mutationRun("lib", true, null, listOf("t")).script.substringBefore(" path "),
        )
        assertEquals("dart run tool/mutation/tree.dart", c.treeLoad().script.substringBefore(" --history"))
    }

    @Test
    fun `bash paths`() {
        assertEquals("/c/a b/c", bashPath(Path.of("""C:\a b\c""")))
        assertEquals("rel/x", bashPath(Path.of("rel/x")))
    }

    @Test
    fun `plugin build runs gradle in the plugin folder`() {
        val c = commands.pluginBuild()
        assertEquals("./gradlew buildPlugin", c.script)
        assertEquals(Path.of("""C:\My Repo\mobile\app\tool\mutation\ui"""), c.workDir)
    }
}
