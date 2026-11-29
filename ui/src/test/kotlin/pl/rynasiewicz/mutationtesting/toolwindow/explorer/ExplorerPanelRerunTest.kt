package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExplorerPanelRerunTest {
    @Test
    fun `update link and re-run button reach one confirmation call site`() {
        val panel = File("src/main/kotlin/pl/rynasiewicz/mutationtesting/toolwindow/explorer/ExplorerPanel.kt").readText()
        assertEquals(1, Regex("""ExplorerRerun\.Launcher\(""").findAll(panel).count())
        assertTrue("""addAction("Update") { rerunWizard(forUpdate = true) }""" in panel)
        assertTrue("{ rerunWizard(forUpdate = false) }" in panel)
    }

    @Test
    fun `panel empty-state wizard link goes through the launcher`() {
        val panel = File("src/main/kotlin/pl/rynasiewicz/mutationtesting/toolwindow/explorer/ExplorerPanel.kt").readText()
        assertEquals(1, Regex("""WizardDialog\.show\(""").findAll(panel).count())
    }
}
