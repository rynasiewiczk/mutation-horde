package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

class ExplorerThemeHygieneTest {
    private val sources = listOf("src/main", "../core/src/main").map { File("$it/kotlin/pl/rynasiewicz/mutationtesting/toolwindow/explorer") }.flatMap { it.walk().toList() }.asSequence().filter { it.extension == "kt" }.toList()

    private fun hits(vararg banned: String) = sources.flatMap { f ->
        val text = f.readText()
        banned.filter { it in text }.map { "${f.name}: $it" }
    }

    @Test
    fun `both source roots are scanned`() {
        val roots = sources.map { if ("core" in it.path) "core" else "ui" }.toSet()
        assertEquals(setOf("core", "ui"), roots)
    }

    @Test
    fun `no hard-coded greys remain`() {
        assertEquals(emptyList<String>(), hits("color='gray'", "JBColor.GRAY"))
    }

    @Test
    fun `a folder row has no trailing slash`() {
        assertEquals(emptyList<String>(), hits("append(\"/\""))
    }
}
