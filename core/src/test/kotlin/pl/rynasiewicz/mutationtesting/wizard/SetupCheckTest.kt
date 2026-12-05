package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Os
import java.nio.file.Path

class SetupCheckTest {
    @TempDir
    lateinit var root: Path

    private val nothingInstalled = VersionProbe { _, _, _ -> VersionProbe.Output.NotStarted }

    @Test
    fun `it checks the bundled descriptor of the adapter id with a dialog title naming the adapter`() {
        val report = SetupCheck.run("dart_mutant", root, trusted = true, os = Os.LINUX, probe = nothingInstalled)!!
        assertEquals("Setup Check: dart_mutant", report.title)
        val descriptor = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }
        assertEquals(descriptor.prerequisites.map { it.description }, report.rows.map { it.description })
    }

    @Test
    fun `a failed row carries a fix-it line and the cause, a passing row none`() {
        val installed = VersionProbe { argv, _, _ ->
            if (argv.first().startsWith("flutter")) VersionProbe.Output.Exited(0, "Flutter 3.38.1", "") else VersionProbe.Output.NotStarted
        }
        val rows = SetupCheck.run("dart_mutant", root, trusted = true, os = Os.LINUX, probe = installed)!!.rows
        val flutter = rows.single { it.description.contains("Flutter") }
        assertEquals(PrerequisiteCheck.Status.OK, flutter.status)
        assertNull(flutter.fixIt)
        val tool = rows.first { it.status == PrerequisiteCheck.Status.MISSING }
        assertTrue(tool.fixIt!!.isNotBlank())
        assertTrue(tool.detail!!.contains("could not be started"), tool.detail)
    }

    @Test
    fun `an unknown adapter id has no check`() {
        assertNull(SetupCheck.run("custom", root, trusted = true))
    }

    @Test
    fun `before trust a repo-relative probe never runs and the others do`() {
        val relative = Prerequisite.Tool("mvnw", "Maven wrapper", "hint", listOf("./mvnw", "-v"), null, "(\\d+)", null)
        val plain = Prerequisite.Tool("java", "Java", "hint", listOf("java", "-version"), null, "(\\d+)", null)
        val base = AdapterDescriptors.bundled().first()
        val ran = mutableListOf<String>()
        val probe = VersionProbe { argv, _, _ -> ran += argv.first(); VersionProbe.Output.Exited(0, "21", "") }
        val report = SetupCheck.run(base.id, root, trusted = false, os = Os.LINUX, probe = probe, descriptors = listOf(base.copy(prerequisites = listOf(relative, plain))))!!
        assertEquals(listOf("java"), ran)
        assertEquals(1, report.skipped)
        assertEquals(listOf("Java"), report.rows.map { it.description })
    }

    @Test
    fun `after trust every probe runs`() {
        val relative = Prerequisite.Tool("mvnw", "Maven wrapper", "hint", listOf("./mvnw", "-v"), null, "(\\d+)", null)
        val base = AdapterDescriptors.bundled().first()
        val ran = mutableListOf<String>()
        val probe = VersionProbe { argv, _, _ -> ran += argv.first(); VersionProbe.Output.Exited(0, "3", "") }
        SetupCheck.run(base.id, root, trusted = true, os = Os.LINUX, probe = probe, descriptors = listOf(base.copy(prerequisites = listOf(relative))))
        assertEquals(listOf("./mvnw"), ran)
    }

    @Test
    fun `a probe with an env reference in argv0 is kept whether or not the project is trusted`() {
        val envProbe = Prerequisite.Tool("x", "X", "hint", listOf("\${env:TOOL_HOME}/bin/x", "--version"), null, "(d+)", null)
        val base = AdapterDescriptors.bundled().first()
        val probe = VersionProbe { _, _, _ -> VersionProbe.Output.Exited(0, "1", "") }
        for (trusted in listOf(true, false)) {
            val report = SetupCheck.run(base.id, root, trusted = trusted, os = Os.LINUX, probe = probe, descriptors = listOf(base.copy(prerequisites = listOf(envProbe))))!!
            assertEquals(0, report.skipped, "trusted=$trusted")
        }
    }
}
