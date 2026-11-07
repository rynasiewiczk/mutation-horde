package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Path

/** What the wizard writes for every fixture under `wizard-fixtures/`; hermetic, no adapter command runs. */
class WizardFixtureGenerationTest {
    @TempDir
    lateinit var scratch: Path

    @Test
    fun `every bundled descriptor has a fixture`() {
        assertEquals(emptyList<String>(), WizardFixtures.unfixtured(AdapterDescriptors.bundled(), WizardFixtures.discover()))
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

    companion object {
        @JvmStatic
        fun fixtures() = WizardFixtures.discover()
    }
}
