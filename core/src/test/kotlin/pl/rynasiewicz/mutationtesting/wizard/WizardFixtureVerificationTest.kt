package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.contract.ContractGate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.EditorLock
import pl.rynasiewicz.mutationtesting.controller.JavaProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.RunSlots
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/**
 * Each fixture through the whole wizard for real: generate with default answers, write both files,
 * extract the bundled adapter, then verification, which runs the
 * descriptor's setup and the adapter's `prepare` itself. Slow and
 * tool-dependent, so it runs as `./gradlew adapterContractTest`. The descriptor's own tool checks
 * decide: a tool that is not installed skips the fixture, one older than the descriptor allows fails
 * it. Needs network access on a cold cache: `dart pub get`, the Gradle and Maven wrappers and the
 * PIT, JUnit and Kotlin artifacts are downloaded on first use.
 */
@Tag("adapter")
class WizardFixtureVerificationTest {
    @TempDir
    lateinit var scratch: Path

    private val noLock = object : EditorLock {
        override fun lock(files: List<Path>) = Unit
        override fun unlock(files: List<Path>) = Unit
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fixtures")
    fun `default answers reach a passing verification with the expected target count`(fixture: WizardFixture) {
        ContractGate.assumeSelected(ContractGate.familyOf(fixture.descriptorId))
        when (val gate = WizardFixtures.toolGate(fixture)) {
            is WizardFixtures.ToolGate.Skip -> ContractGate.toolMissing(gate.reason)
            is WizardFixtures.ToolGate.TooOld -> fail(gate.reason)
            WizardFixtures.ToolGate.Ready -> Unit
        }
        val project = WizardFixtures.materialize(fixture, scratch.resolve(fixture.case))
        // A vanilla project gets the snippet the wizard shows, as a user pastes it; then nothing may still be missing.
        if (fixture.missingInBuild.isNotEmpty()) {
            val hint = WizardFixtures.applyListenerHint(fixture, project)
            assertEquals(emptyList<String>(), WizardFixtures.failingBuildPrerequisites(fixture, project).map { it.prerequisite.id }, hint)
        }
        // A fresh clone on a machine that never ran Maven: an empty local repository, so nothing the build needs may
        // come from `~/.m2`, and no `prepare` step may install the listener there.
        val localRepo = scratch.resolve("local-repo")
        if (fixture.descriptorId == "pit-maven") {
            Files.createDirectories(project.resolve(".mvn"))
            Files.writeString(project.resolve(".mvn/maven.config"), "-Dmaven.repo.local=${localRepo.invariantSeparatorsPathString}\n")
        }
        // The tool version this run tests (release matrix cells), not the one the fixture's build happens to name.
        WizardFixtures.pinToolVersions(project)
        val generated = WizardFixtures.generate(fixture, project)
        Files.writeString(project.resolve(ConfigFiles.COMMITTED), ConfigJson.mapper.writeValueAsString(generated.committed))
        Files.writeString(project.resolve(ConfigFiles.LOCAL), ConfigJson.mapper.writeValueAsString(generated.local))
        val descriptor = AdapterDescriptors.bundled().single { it.id == fixture.descriptorId }
        assertInstanceOf(ExtractionResult.Extracted::class.java, AdapterExtraction.extract(project, descriptor))
        val loaded = ConfigLoader.load(project, emptyList())
        assertEquals(emptyList<Any>(), loaded.errors)
        val workspace = loaded.config!!.workspaces!!.single()

        val root = project.resolve(workspace.root!!)
        val result = WizardVerification(CommandRunner(JavaProcessLauncher(), RunSlots(), noLock), { true })
            .verify(workspace, root, descriptor.verifySetup(root))

        val steps = assertInstanceOf(WizardVerification.Result.Checked::class.java, result).steps
        assertEquals(emptyList<WizardVerification.Step>(), steps.filterNot { it.ok }, steps.toString())
        // describe's identity line ends in "(<tool> <version>)" when the adapter names its tool.
        val describe = steps.single { it.name == WizardVerification.DESCRIBE }.message
        Regex("""\((\S+) (\S+)\)$""").find(describe)?.destructured?.let { (tool, version) -> ContractGate.checkTool(tool, version) }
        val targets = steps.single { it.name == WizardVerification.TARGETS }.message
        // An adapter's listTargets may also list folders (dart_mutant lists lib/): `verifiedTargets` then holds its count.
        val expectedTargets = (fixture.expected["verifiedTargets"] ?: fixture.expected["targets"]).asInt()
        assertEquals("$expectedTargets targets", targets)
        if (fixture.descriptorId.startsWith("pit-")) assertNull(workspace.adapter?.prepare, "the PIT routes need no prepare step")
        if (fixture.descriptorId == "pit-maven") {
            assertTrue(Files.isDirectory(localRepo.resolve("org/pitest")), "describe resolved PIT into the empty repository")
            assertFalse(Files.exists(localRepo.resolve("pl/rynasiewicz")), "the listener is read from the bundled tail, never installed")
        }
    }

    companion object {
        @JvmStatic
        fun fixtures() = WizardFixtures.discover()
    }
}
