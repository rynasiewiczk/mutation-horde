package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.icons.AllIcons
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.MutationTerms

class ExplorerActionsTest {
    @Test
    fun `Run Stale becomes Run Outdated`() {
        assertEquals("Run Outdated", ExplorerActions.spec(ExplorerActions.RUN_OUTDATED).text)
        assertFalse(ExplorerActions.specs.keys.any { "Stale" in it })
        assertFalse(ExplorerLaunch.description("Run Outdated").isBlank())
    }

    @Test
    fun `Run Survivors uses the rerun-failed icon`() {
        assertSame(AllIcons.RunConfigurations.RerunFailedTests, ExplorerActions.spec(SurvivorRun.TEXT).icon)
    }

    @Test
    fun `dismiss is relabelled`() {
        assertEquals("Dismiss 'Outdated: tests changed'", ExplorerActions.spec(ExplorerActions.DISMISS).text)
    }

    @Test
    fun `the gear group holds Settings, Rerun Wizard and Restore Dismissed Badges`() {
        assertEquals(listOf("Settings", MutationTerms.RERUN_WIZARD, "Restore Dismissed Badges"), ExplorerActions.gear)
        ExplorerActions.gear.forEach { ExplorerActions.spec(it) }
    }
}
