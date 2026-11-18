package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.icons.AllIcons
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.StaleReason
import pl.rynasiewicz.mutationtesting.controller.Staleness
import pl.rynasiewicz.mutationtesting.MutationTerms

class ExplorerActionsTest {
    @Test
    fun `Run Stale becomes Run Outdated`() {
        assertEquals("Run Outdated", ExplorerActions.spec(ExplorerActions.RUN_OUTDATED).text)
        assertFalse(ExplorerActions.specs.keys.any { "Stale" in it })
        assertFalse(ExplorerLaunch.description("Run Outdated").isBlank())
    }

    @Test
    fun `Run on changes since makes a subset diff run over the typed base`() {
        val run = pl.rynasiewicz.mutationtesting.runconfig.RunSettings(workspace = "app", target = "lib")
        val diff = ExplorerActions.sinceSettings(run, " origin/main ")!!
        assertEquals("origin/main", diff.since)
        assertEquals(true, diff.subset)
        assertEquals("lib", diff.target)
        assertEquals(null, ExplorerActions.sinceSettings(run, "  "))
        assertEquals(null, ExplorerActions.sinceSettings(run, "--upload-pack=x"))
        assertFalse(ExplorerLaunch.description(ExplorerActions.RUN_SINCE).isBlank())
        assertEquals("origin/main", pl.rynasiewicz.mutationtesting.runconfig.RunSettings.fromMap(diff.toMap()).since)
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

    private fun target(reason: StaleReason, key: String? = null, change: TestChange = TestChange.CHANGED) =
        ExplorerTarget("lib/a.dart", Staleness(reason), ScoreLabel("-", null), emptyList(), null, dismissKey = key, testChange = change)

    @Test
    fun `hover dismiss shows on tests changed and tests added rows`() {
        assertTrue(ExplorerActions.dismissOnHover(target(StaleReason.TESTS_CHANGED, "lib/a.dart|h1")))
        assertTrue(ExplorerActions.dismissOnHover(target(StaleReason.TESTS_CHANGED, "lib/a.dart|h2", TestChange.ADDED)))
    }

    @Test
    fun `hover dismiss hides on every other row`() {
        listOf(StaleReason.NO_RUN, StaleReason.SOURCE_CHANGED, StaleReason.CONFIG_CHANGED, StaleReason.PARTIAL_ONLY, StaleReason.DEPS_MAYBE)
            .forEach { assertFalse(ExplorerActions.dismissOnHover(target(it)), it.name) }
        assertFalse(ExplorerActions.dismissOnHover(target(StaleReason.TESTS_CHANGED, null)))
        assertFalse(ExplorerActions.dismissOnHover(null))
    }

    @Test
    fun `hover and menu dismiss the same workspace-qualified key`() {
        val node = target(StaleReason.TESTS_CHANGED, "lib/a.dart|h1")
        assertEquals(listOf("app|lib/a.dart|h1"), ExplorerActions.dismissEntries("app", node))
        assertEquals(TestsChangedDismissal.keys(node).map { "app|$it" }, ExplorerActions.dismissEntries("app", node))
    }
}
