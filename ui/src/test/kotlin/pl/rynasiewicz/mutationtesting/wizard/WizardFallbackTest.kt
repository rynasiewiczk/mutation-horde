package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.controller.AdapterProcess
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.EditorLock
import pl.rynasiewicz.mutationtesting.controller.ProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.RunSlots
import java.nio.file.Files
import java.nio.file.Path

/**
 * The fallback paths of the spec's acceptance decision (no marker, missing prerequisite, untrusted
 * project), each driven through the wizard on a fixture project rather than one unit in isolation.
 * Hermetic: no tool is probed and no adapter command is started.
 */
class WizardFallbackTest {
    @TempDir
    lateinit var scratch: Path

    private val descriptors = AdapterDescriptors.bundled()
    private val dartFixture = WizardFixtures.discover().single { it.toString() == "dart_mutant/plain" }

    @Test
    fun `fallback - no marker offers manual and custom and proposes nothing`() {
        val project = Files.createDirectories(scratch.resolve("empty"))
        Files.writeString(project.resolve("README.md"), "nothing to build\n")

        val detected = WorkspaceDetection.detect(project, descriptors, project)

        assertEquals(emptyList<WorkspaceProposal>(), detected.proposals)
        assertEquals(listOf(WorkspaceDetection.Fallback.MANUAL, WorkspaceDetection.Fallback.CUSTOM), detected.fallbacks)
    }

    @Test
    fun `fallback - a missing prerequisite on a detected project is reported with its install hint`() {
        val project = WizardFixtures.materialize(dartFixture, scratch.resolve("plain")).toAbsolutePath().normalize()
        val proposal = WorkspaceDetection.detect(project, descriptors, project).proposals.single { it.checked }
        val probed = mutableListOf<String>()
        val nothingInstalled = VersionProbe { argv, _ -> probed += argv.first(); VersionProbe.Output.NotStarted }

        val results = PrerequisiteCheck.check(proposal.descriptor, project.resolve(proposal.root), probe = nothingInstalled)
            .associateBy { it.prerequisite.id }

        val dartMutant = results.getValue("dartMutant")
        assertEquals(PrerequisiteCheck.Status.MISSING, dartMutant.status)
        assertEquals("dart pub global activate dart_mutant", dartMutant.hint)
        assertEquals(PrerequisiteCheck.Status.MISSING, results.getValue("flutter").status)
        assertTrue(probed.none { "install" in it || "activate" in it }, probed.toString())
    }

    @Test
    fun `fallback - an untrusted project generates its config but verification starts nothing`() {
        val project = WizardFixtures.materialize(dartFixture, scratch.resolve("plain")).toAbsolutePath().normalize()
        val generated = WizardFixtures.generate(dartFixture, project)
        Files.writeString(project.resolve(ConfigFiles.COMMITTED), ConfigJson.mapper.writeValueAsString(generated.committed))
        Files.writeString(project.resolve(ConfigFiles.LOCAL), ConfigJson.mapper.writeValueAsString(generated.local))
        val workspace = ConfigLoader.load(project, emptyList()).config!!.workspaces!!.single()
        val started = mutableListOf<List<String>>()
        val launcher = ProcessLauncher { argv, _, _ -> started += argv; error("started $argv in an untrusted project") }
        val noLock = object : EditorLock {
            override fun lock(files: List<Path>) = Unit
            override fun unlock(files: List<Path>) = Unit
        }
        val descriptor = descriptors.single { it.id == dartFixture.descriptorId }
        val root = project.resolve(workspace.root!!)

        val result = WizardVerification(CommandRunner(launcher, RunSlots(), noLock), { false })
            .verify(workspace, root, descriptor.verifySetup(root))

        assertTrue("trust" in assertInstanceOf(WizardVerification.Result.Skipped::class.java, result).reason)
        assertEquals(emptyList<List<String>>(), started)
    }
}
