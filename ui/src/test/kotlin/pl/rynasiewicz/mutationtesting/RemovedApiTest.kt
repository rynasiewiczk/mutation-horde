package pl.rynasiewicz.mutationtesting

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.readText

/** Source-level guard for the API scheduled for removal; the Plugin Verifier run is the integration-tier proof. */
class RemovedApiTest {
    private val main = Path.of("src/main")
    private val sources = Files.walk(main.resolve("kotlin")).use { it.toList() }.filter { it.extension == "kt" }

    @Test
    fun `no source uses the removed names`() {
        val banned = listOf("HideableDecorator(", "import com.intellij.ui.HideableDecorator", "override fun isApplicable", "isDoNotActivateOnStart", "SimpleListCellRenderer.create")
        val offenders = sources.filter { f -> f.fileName.toString() != "Collapsible.kt" }.flatMap { f -> banned.filter { it in f.readText() }.map { "$f: $it" } }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun `the tool window is registered not to activate on start`() {
        val xml = main.resolve("resources/META-INF/plugin.xml").readText()
        assertTrue(Regex("""<toolWindow id="Mutation Explorer"[^>]*doNotActivateOnStart="true"""").containsMatchIn(xml))
    }

    @Test
    fun `the Explorer loads its first-run inputs on a pooled thread`() {
        val panel = main.resolve("kotlin/pl/rynasiewicz/mutationtesting/toolwindow/explorer/ExplorerPanel.kt").readText()
        assertTrue("executeOnPooledThread { state.refresh() }" in panel)
    }
}
