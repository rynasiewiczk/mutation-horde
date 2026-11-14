package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExplorerLaunchTest {
    @Test
    fun `every toolbar action has a non-blank description`() {
        val names = listOf("Run", "Run Outdated", "Copy as Prompt", "Needs Attention", "Sort by Status", "Refresh", "Settings", "Restore Dismissed Badges", pl.rynasiewicz.mutationtesting.MutationTerms.RERUN_WIZARD)
        names.forEach { assertTrue(ExplorerLaunch.description(it).isNotBlank(), it) }
    }

    @Test
    fun `run without a selection says to select a folder or file`() {
        assertEquals("Select a folder or file to run", ExplorerLaunch.disabledReason(ExplorerLaunch.RunState(selected = false, relatedTests = 0, keptTests = 0)))
    }

    @Test
    fun `run with a selection but no related tests names that`() {
        val reason = requireNotNull(ExplorerLaunch.disabledReason(ExplorerLaunch.RunState(selected = true, relatedTests = 0, keptTests = 0)))
        assertTrue("no related tests" in reason, reason)
    }

    @Test
    fun `run with every related test unticked says to tick one`() {
        val reason = requireNotNull(ExplorerLaunch.disabledReason(ExplorerLaunch.RunState(selected = true, relatedTests = 2, keptTests = 0)))
        assertTrue("Tick" in reason, reason)
    }

    @Test
    fun `runnable selection has no reason`() {
        assertNull(ExplorerLaunch.disabledReason(ExplorerLaunch.RunState(selected = true, relatedTests = 2, keptTests = 1)))
    }

    @Test
    fun `the re-run description is keyed by the terms constant`() {
        val src = java.io.File("src/main/kotlin/pl/rynasiewicz/mutationtesting/toolwindow/explorer/ExplorerLaunch.kt").readText()
        assertTrue("MutationTerms.RERUN_WIZARD to " in src)
        assertTrue("\"Re-run Setup Wizard\"" !in src)
    }
}
