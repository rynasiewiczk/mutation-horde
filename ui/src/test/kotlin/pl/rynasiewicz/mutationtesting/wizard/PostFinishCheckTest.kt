package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.controller.AdapterProcess
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.EditorLock
import pl.rynasiewicz.mutationtesting.controller.FakeNode
import pl.rynasiewicz.mutationtesting.controller.ProcNode
import pl.rynasiewicz.mutationtesting.controller.ProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.RunSlots
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

class PostFinishCheckTest {
    @TempDir
    lateinit var project: Path

    /** Every command exits 0 with no output; records each argv. */
    private class Launcher : ProcessLauncher {
        val started = mutableListOf<List<String>>()
        override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess {
            started += argv
            return object : AdapterProcess {
                override val stdout: InputStream = ByteArrayInputStream(ByteArray(0))
                override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
                override val tree: ProcNode = FakeNode("proc")
                override fun waitFor(timeout: Duration) = true
                override fun exitCode() = 0
            }
        }
    }

    private val noLock = object : EditorLock {
        override fun lock(files: List<Path>) = Unit
        override fun unlock(files: List<Path>) = Unit
    }

    private val probed = mutableListOf<List<String>>()
    private val probe = VersionProbe { argv, _ ->
        probed += argv
        VersionProbe.Output.NotStarted
    }

    private fun check(launcher: Launcher, trusted: Boolean = true) = PostFinishCheck(
        WizardVerification(CommandRunner(launcher, RunSlots(), noLock, Os.LINUX), { trusted }),
        probe,
        Os.LINUX,
    )

    private fun finishMaven(): WizardFlow.Finished {
        Files.writeString(project.resolve("pom.xml"), "<project><artifactId>demo</artifactId></project>\n")
        val flow = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 8)
        flow.next()
        flow.next()
        return flow.finish()
    }

    @Test
    fun `a Maven PIT workspace is checked with pit-maven's prerequisites and setup`() {
        val finished = finishMaven()
        val maven = AdapterDescriptors.bundled().single { it.id == "pit-maven" }

        val report = check(Launcher()).run(project, finished)

        val ws = report.workspaces.single()
        assertEquals("pit-maven", ws.descriptor?.id)
        assertEquals(maven.prerequisites.map { it.id }, ws.prerequisites.map { it.prerequisite.id })
        assertEquals(listOf(listOf("java", "-version")), probed)
        assertEquals(maven.verifySetup(project, Os.LINUX), ws.setup)
        assertFalse("No bundled descriptor" in report.text, report.text)
    }

    @Test
    fun `a workspace without a bundled descriptor says its prerequisites were not checked`() {
        val maven = finishMaven()
        val finished = maven.copy(workspaces = maven.workspaces.map { it.copy(descriptor = null) })

        val report = check(Launcher()).run(project, finished)

        assertEquals(emptyList<List<String>>(), probed)
        val name = finished.workspaces.single().name
        assertTrue("$name:\n  No bundled descriptor: prerequisites not checked." in report.text, report.text)
    }

    @Test
    fun `an untrusted project is skipped, reported, and launches nothing`() {
        val finished = finishMaven()
        val launcher = Launcher()

        val report = check(launcher, trusted = false).run(project, finished)

        assertInstanceOf(WizardVerification.Result.Skipped::class.java, report.workspaces.single().verification)
        assertEquals(emptyList<List<String>>(), launcher.started)
        assertTrue("Verification skipped" in report.text, report.text)
        assertFalse(report.ok)
    }

    @Test
    fun `a MISSING prerequisite is listed with its hint`() {
        val finished = finishMaven()

        val report = check(Launcher(), trusted = false).run(project, finished)

        val java = AdapterDescriptors.bundled().single { it.id == "pit-maven" }.prerequisites.first { it.id == "java" }
        assertTrue("${java.description}: MISSING" in report.text, report.text)
        assertTrue(java.hint in report.text, report.text)
    }

    @Test
    fun `a written config that fails to load is reported, not thrown`() {
        val finished = finishMaven()
        Files.writeString(project.resolve(ConfigFiles.COMMITTED), "{ not json")

        val report = check(Launcher()).run(project, finished)

        assertFalse(report.ok)
        assertTrue(report.configErrors.isNotEmpty())
        assertTrue("The written configuration has errors" in report.text, report.text)
    }
}
