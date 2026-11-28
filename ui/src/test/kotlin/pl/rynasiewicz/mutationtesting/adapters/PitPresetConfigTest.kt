package pl.rynasiewicz.mutationtesting.adapters

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.LocatedError
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * The ui project's and the JVM validation fixture's committed configs: valid, and declaring what spec.md decision 12 says.
 * Only the committed file is loaded: a developer's gitignored `.mutation-controller.local.json` must not change the result.
 */
class PitPresetConfigTest {
    @ParameterizedTest
    @ValueSource(strings = [".", "../validation/jvm"])
    fun `a committed PIT config validates and declares liveEvents, not stableIds or mutantTimeout, and mutantTarget only in the fixture`(
        root: String,
        @TempDir scratch: Path,
    ) {
        val committed = Path.of(root).toAbsolutePath().normalize().resolve(".mutation-controller.json")
        Files.copy(committed, scratch.resolve(".mutation-controller.json"), StandardCopyOption.REPLACE_EXISTING)
        val result = ConfigLoader.load(scratch, emptyList())
        assertEquals(emptyList<LocatedError>(), result.errors)
        // The ui config declares several workspaces (ui and core), each on the same PIT adapter; check every one.
        val workspaces = result.config!!.workspaces!!
        assertTrue(workspaces.isNotEmpty())
        for (workspace in workspaces) {
            val adapter = workspace.adapter!!
            val capabilities = adapter.capabilities.orEmpty()
            assertTrue(Capability.LIVE_EVENTS in capabilities)
            assertFalse(Capability.STABLE_IDS in capabilities || Capability.MUTANT_TIMEOUT in capabilities)
            // The fixture config mirrors the shipped PIT descriptor; the project's own configs predate mutantTarget.
            assertEquals(root.endsWith("validation/jvm"), Capability.MUTANT_TARGET in capabilities)
            assertFalse(adapter.mutatesInPlace == true)
        }
    }
}
