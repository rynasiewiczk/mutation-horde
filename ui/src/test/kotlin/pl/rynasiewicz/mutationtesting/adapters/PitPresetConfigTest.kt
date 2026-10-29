package pl.rynasiewicz.mutationtesting.adapters

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.LocatedError
import java.nio.file.Path

/** The PIT presets' committed configs: valid, and declaring what spec.md decision 12 says. */
class PitPresetConfigTest {
    @ParameterizedTest
    @ValueSource(strings = [".", "../adapters/pit/presets/maven"])
    fun `a PIT preset validates and declares stableIds and liveEvents, not mutantTimeout or mutantTarget`(root: String) {
        val result = ConfigLoader.load(Path.of(root).toAbsolutePath().normalize(), emptyList())
        assertEquals(emptyList<LocatedError>(), result.errors)
        val adapter = result.config!!.workspaces!!.single().adapter!!
        val capabilities = adapter.capabilities.orEmpty()
        assertTrue(Capability.STABLE_IDS in capabilities && Capability.LIVE_EVENTS in capabilities)
        assertFalse(Capability.MUTANT_TIMEOUT in capabilities || Capability.MUTANT_TARGET in capabilities)
        assertFalse(adapter.mutatesInPlace == true)
    }
}
