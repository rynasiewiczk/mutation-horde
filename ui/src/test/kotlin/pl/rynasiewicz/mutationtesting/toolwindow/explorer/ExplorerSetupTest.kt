package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import com.intellij.openapi.project.Project
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.FileLocation
import pl.rynasiewicz.mutationtesting.config.LocatedError
import java.nio.file.Path

class ExplorerSetupTest {
    @TempDir
    lateinit var project: Path

    @Test
    fun `open config targets the lowest line, not the reported order`() {
        val target = ExplorerSetup.configTarget(project, listOf(err(9), err(null), err(3), err(5)))
        assertEquals(FileLocation(file(), 3, 1), target)
    }

    @Test
    fun `an error with no known line opens the committed file at the top`() {
        assertEquals(FileLocation(project.resolve(ConfigFiles.COMMITTED), 1, 1), ExplorerSetup.configTarget(project, listOf(err(null))))
    }

    private fun file(): Path = project.resolve(ConfigFiles.COMMITTED)

    private fun err(line: Int?, pointer: String = "/workspaces") =
        LocatedError(pointer, "required", line?.let { FileLocation(file(), it, 1) })

    @Test
    fun `wrap breaks long text after spaces and path separators within the limit`() {
        assertEquals(listOf("No config in", "C:\\Users\\", "alice\\Project"), ExplorerSetup.wrap("No config in C:\\Users\\alice\\Project", 14))
        assertEquals(listOf("abcd", "ef"), ExplorerSetup.wrap("abcdef", 4))
        assertEquals(listOf("short"), ExplorerSetup.wrap("short", 40))
        assertEquals(emptyList<String>(), ExplorerSetup.wrap("  ", 4))
    }

    private fun fakeProject(): Project =
        java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Project::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "fake project"
                else -> null
            }
        } as Project

    @Test
    fun `the trust link grants trust through the platform API`() {
        val p = fakeProject()
        val calls = mutableListOf<Pair<Project, Boolean>>()
        ExplorerSetup.grantTrust(p) { proj, value -> calls += proj to value }
        assertEquals(listOf(p to true), calls)
    }

    @Test
    fun `the trust confirmation names the config file, warns about arbitrary code and has the agreed buttons`() {
        assertEquals("Trust Project to Run Mutation Commands?", ExplorerSetup.TRUST_DIALOG_TITLE)
        assertEquals("Trust Project", ExplorerSetup.TRUST_DIALOG_YES)
        assertEquals("Don't Trust", ExplorerSetup.TRUST_DIALOG_NO)
        assertTrue(ExplorerSetup.trustDialogText.contains(".mutation-controller.json"))
        assertTrue(ExplorerSetup.trustDialogText.contains("execute any code"))
        assertFalse(ExplorerSetup.trustDialogText.contains("config change"), "the no-re-prompt note belongs on the Learn more page")
    }

    @Test
    fun `declining the confirmation trusts nothing, accepting trusts once`() {
        val p = fakeProject()
        val calls = mutableListOf<Pair<Project, Boolean>>()
        assertFalse(ExplorerSetup.confirmAndGrantTrust(p, ask = { false }) { proj, v -> calls += proj to v })
        assertEquals(emptyList<Pair<Project, Boolean>>(), calls)
        val shown = mutableListOf<String>()
        assertTrue(ExplorerSetup.confirmAndGrantTrust(p, ask = { shown += it; true }) { proj, v -> calls += proj to v })
        assertEquals(listOf(p to true), calls)
        assertEquals(listOf(ExplorerSetup.trustDialogText), shown)
    }

    @Test
    fun `a trust grant for this project refreshes the panel and one for another project does not`() {
        val p = fakeProject()
        var refreshes = 0
        val listener = ExplorerSetup.trustListener(p) { refreshes++ }

        listener.onProjectTrusted(fakeProject())
        assertEquals(0, refreshes)
        listener.onProjectTrusted(p)
        assertEquals(1, refreshes)
    }
}
