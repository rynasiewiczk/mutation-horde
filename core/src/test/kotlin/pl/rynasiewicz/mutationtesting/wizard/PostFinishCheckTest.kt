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

    /** Every command exits [exitCode] with no output after running [onStart]; records each argv. */
    private class Launcher(private val exitCode: Int = 0, private val onStart: (List<String>) -> Unit = {}) : ProcessLauncher {
        val started = mutableListOf<List<String>>()
        override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess {
            started += argv
            onStart(argv)
            return object : AdapterProcess {
                override val stdout: InputStream = ByteArrayInputStream(ByteArray(0))
                override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
                override val tree: ProcNode = FakeNode("proc")
                override fun waitFor(timeout: Duration) = true
                override fun exitCode() = this@Launcher.exitCode
            }
        }
    }

    private val noLock = object : EditorLock {
        override fun lock(files: List<Path>) = Unit
        override fun unlock(files: List<Path>) = Unit
    }

    private val probed = mutableListOf<List<String>>()
    private val probe = VersionProbe { argv, _, _ ->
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
        assertTrue("${java.description}: Not found" in report.text, report.text)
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

    private val dart = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }
    private val pubGet = dart.prerequisites.single { it.id == "adapterPubGet" } as Prerequisite.File

    /** The Maven flow's workspace checked against dart_mutant's descriptor, keeping only [ids]. */
    private fun finishedWithDart(vararg ids: String): WizardFlow.Finished {
        val maven = finishMaven()
        val descriptor = dart.copy(prerequisites = dart.prerequisites.filter { it.id in ids })
        return maven.copy(workspaces = maven.workspaces.map { it.copy(descriptor = descriptor) })
    }

    private fun packageConfig(): Path =
        Path.of(PrerequisiteCheck.expand(pubGet.path, PrerequisiteCheck.generationValues(dart, project)))

    private val createsPackageConfig: (List<String>) -> Unit = { argv ->
        if ("pub" in argv) packageConfig().also { Files.createDirectories(it.parent) }.let { Files.writeString(it, "{}") }
    }

    private fun setupStep(report: PostFinishCheck.Report) =
        (report.workspaces.single().verification as WizardVerification.Result.Checked).steps.first { it.name == WizardVerification.SETUP }

    @Test
    fun `a prerequisite setup creates is OK once setup has run`() {
        val report = check(Launcher(onStart = createsPackageConfig)).run(project, finishedWithDart("adapterPubGet"))

        val ws = report.workspaces.single()
        assertEquals(listOf(PrerequisiteCheck.Status.OK), ws.prerequisites.map { it.status })
        assertTrue(setupStep(report).ok)
        assertFalse("Not found" in report.text, report.text)
        assertFalse("Created during setup" in report.text, report.text)
    }

    @Test
    fun `a failed setup shows the prerequisite MISSING and setup FAILED`() {
        val report = check(Launcher(exitCode = 1)).run(project, finishedWithDart("adapterPubGet"))

        assertTrue("${pubGet.description}: Not found" in report.text, report.text)
        assertTrue("FAILED ${WizardVerification.SETUP}" in report.text, report.text)
        assertFalse(report.ok)
    }

    @Test
    fun `an untrusted project reports the prerequisite as WILL_RUN_IN_SETUP`() {
        val report = check(Launcher(), trusted = false).run(project, finishedWithDart("adapterPubGet"))

        assertTrue("${pubGet.description}: Created during setup" in report.text, report.text)
        assertFalse(report.ok)
    }

    @Test
    fun `setup exiting 0 without creating the file leaves it MISSING`() {
        val report = check(Launcher()).run(project, finishedWithDart("adapterPubGet"))

        assertTrue(setupStep(report).ok)
        assertEquals(listOf(PrerequisiteCheck.Status.MISSING), report.workspaces.single().prerequisites.map { it.status })
        assertTrue("${pubGet.description}: Not found" in report.text, report.text)
        assertFalse(report.ok)
    }

    @Test
    fun `prerequisites setup does not satisfy are probed exactly once`() {
        check(Launcher(onStart = createsPackageConfig)).run(project, finishedWithDart("dartMutant", "flutter", "adapterPubGet"))

        assertEquals(listOf(listOf("dart_mutant", "--version"), listOf("flutter", "--version")), probed)
    }
}
