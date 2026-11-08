package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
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

    @Test
    fun `a committed configuration that fails to load offers setup and names the error`() {
        Files.writeString(project.resolve(ConfigFiles.COMMITTED), "{")
        val errors = listOf("/workspaces: required")

        assertTrue(ExplorerSetup.offersSetup(project, errors))
        assertEquals("Mutation testing configuration failed to load: /workspaces: required", ExplorerSetup.emptyText(project, errors))
    }

    @Test
    fun `empty text is the no-configuration text without a committed file and null for a loaded one`() {
        assertEquals(ExplorerSetup.EMPTY_TEXT, ExplorerSetup.emptyText(project, emptyList()))
        Files.writeString(project.resolve(ConfigFiles.COMMITTED), "{}")
        assertNull(ExplorerSetup.emptyText(project, emptyList()))
    }

    @Test
    fun `wrap breaks long text after spaces and path separators within the limit`() {
        assertEquals(listOf("No config in", "C:\\Users\\", "alice\\Project"), ExplorerSetup.wrap("No config in C:\\Users\\alice\\Project", 14))
        assertEquals(listOf("abcd", "ef"), ExplorerSetup.wrap("abcdef", 4))
        assertEquals(listOf("short"), ExplorerSetup.wrap("short", 40))
        assertEquals(emptyList<String>(), ExplorerSetup.wrap("  ", 4))
    }
}
