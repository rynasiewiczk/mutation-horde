package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import java.nio.file.Files
import java.nio.file.Path

class ExplorerSetupTest {
    @TempDir
    lateinit var project: Path

    @Test
    fun `the setup link is offered when no configuration exists`() {
        assertTrue(ExplorerSetup.offersSetup(project))
    }

    @Test
    fun `the setup link is hidden once the committed configuration exists`() {
        Files.writeString(project.resolve(ConfigFiles.COMMITTED), "{}")
        assertFalse(ExplorerSetup.offersSetup(project))
    }

    @Test
    fun `a local file alone still offers setup`() {
        Files.writeString(project.resolve(ConfigFiles.LOCAL), "{}")
        assertTrue(ExplorerSetup.offersSetup(project))
    }
}
