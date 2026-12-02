package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExplorerLaunchTest {
    @Test
    fun `every toolbar action has a non-blank description`() {
        val names = listOf("Run", "Run Outdated", "Copy as Prompt", "Needs Attention", "Sort by Status", "Refresh", "Settings", "Restore Dismissed Badges", pl.rynasiewicz.mutationtesting.MutationTerms.RERUN_WIZARD)
        names.forEach { assertTrue(ExplorerLaunch.description(it).isNotBlank(), it) }
    }

    @Test
    fun `the re-run description is keyed by the terms constant`() {
        val src = java.io.File("src/main/kotlin/pl/rynasiewicz/mutationtesting/toolwindow/explorer/ExplorerLaunch.kt").readText()
        assertTrue("MutationTerms.RERUN_WIZARD to " in src)
        assertTrue("\"Re-run Setup Wizard\"" !in src)
    }
}
