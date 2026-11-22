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

/** The PIT presets' and the JVM validation fixture's committed configs: valid, and declaring what spec.md decision 12 says. */
class PitPresetConfigTest {
    @ParameterizedTest
    @ValueSource(strings = [".", "../validation/jvm"])
    fun `a PIT preset validates and declares liveEvents, not stableIds, mutantTimeout or mutantTarget`(root: String) {
        val result = ConfigLoader.load(Path.of(root).toAbsolutePath().normalize(), emptyList())
        assertEquals(emptyList<LocatedError>(), result.errors)
        // The ui config declares several workspaces (ui and core), each on the same PIT preset; check every one.
        val workspaces = result.config!!.workspaces!!
        assertTrue(workspaces.isNotEmpty())
        for (workspace in workspaces) {
            val adapter = workspace.adapter!!
            val capabilities = adapter.capabilities.orEmpty()
            assertTrue(Capability.LIVE_EVENTS in capabilities)
            assertFalse(Capability.STABLE_IDS in capabilities || Capability.MUTANT_TIMEOUT in capabilities || Capability.MUTANT_TARGET in capabilities)
            assertFalse(adapter.mutatesInPlace == true)
        }
    }
}
