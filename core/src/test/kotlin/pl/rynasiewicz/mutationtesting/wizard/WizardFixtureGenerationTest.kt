package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import java.nio.file.Files
import java.nio.file.Path

/** What the wizard writes for every fixture under `wizard-fixtures/`; hermetic, no adapter command runs. */
class WizardFixtureGenerationTest {
    @TempDir
    lateinit var scratch: Path

    @Test
    fun `every bundled descriptor has a fixture`() {
        assertEquals(emptyList<String>(), WizardFixtures.unfixtured(AdapterDescriptors.bundled(), WizardFixtures.discover()))
    }

    @Test
    fun `a tsconfig beside package json proposes only the TypeScript descriptor`() {
        val fixture = WizardFixtures.discover().single { it.descriptorId == "strykerjs-ts" && it.case == "ts-suppresses-js" }
        val project = WizardFixtures.materialize(fixture, scratch.resolve(fixture.case)).toAbsolutePath().normalize()

        val detected = WorkspaceDetection.detect(project, AdapterDescriptors.bundled(), project)

        assertEquals(listOf("strykerjs-ts"), detected.proposals.filter { it.checked }.map { it.descriptor.id })
        assertTrue(detected.proposals.none { it.descriptor.id == "strykerjs-js" && it.checked })
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fixtures")
    fun `generated files equal expected json, with no default and no machine path committed`(fixture: WizardFixture) {
        val generated = WizardFixtures.generate(fixture, WizardFixtures.materialize(fixture, scratch.resolve(fixture.case)))

        val problems = WizardFixtures.check(fixture, generated)

        assertEquals(emptyList<String>(), problems) {
            "$fixture differs from expected.json\ncommitted: ${generated.committed.toPrettyString()}\nlocal: ${generated.local.toPrettyString()}"
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fixtures")
    fun `build-file prerequisites fail exactly as expected, each with its snippet hint`(fixture: WizardFixture) {
        val project = WizardFixtures.materialize(fixture, scratch.resolve(fixture.case))

        val failing = WizardFixtures.failingBuildPrerequisites(fixture, project)

        assertEquals(fixture.missingInBuild, failing.map { it.prerequisite.id })
        failing.forEach { assertTrue(project.toString() !in it.hint, it.hint) }
        if (fixture.descriptorId.startsWith("pit-")) failing.filter { it.prerequisite.id == "listener" }.forEach { assertTrue((if (fixture.descriptorId == "pit-gradle") "CONTROLLER_EVENTS" else "pit-listener") in it.hint, it.hint) }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("countedFixtures")
    fun `expected target count equals what discovery finds in the generated workspace`(fixture: WizardFixture) {
        val project = WizardFixtures.materialize(fixture, scratch.resolve(fixture.case))
        val generated = WizardFixtures.generate(fixture, project)
        Files.writeString(project.resolve(ConfigFiles.COMMITTED), ConfigJson.mapper.writeValueAsString(generated.committed))
        Files.writeString(project.resolve(ConfigFiles.LOCAL), ConfigJson.mapper.writeValueAsString(generated.local))
        val loaded = ConfigLoader.load(project, emptyList())
        assertEquals(emptyList<Any>(), loaded.errors)
        val workspace = loaded.config!!.workspaces!!.single()

        val discovered = DefaultDiscovery.discover(workspace, project.resolve(workspace.root!!)).targets.size

        assertEquals(fixture.expected["targets"].asInt(), discovered)
    }

    companion object {
        @JvmStatic
        fun fixtures() = WizardFixtures.discover()

        /** Vanilla cases stop at the listener prerequisite and declare no target count. */
        @JvmStatic
        fun countedFixtures() = WizardFixtures.discover().filter { it.expected.has("targets") }
    }
}
