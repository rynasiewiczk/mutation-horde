package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.console.RerunPlan
import pl.rynasiewicz.mutationtesting.controller.StaleReason
import pl.rynasiewicz.mutationtesting.controller.Staleness
import pl.rynasiewicz.mutationtesting.discovery.DiscoveredTarget
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.RelatedTest
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.report.MutationReport
import java.nio.file.Path

class ExplorerSelectionTest {
    private val test = RelatedTest("test/a_test.dart", listOf("import"))
    private val discovery = Discovery(listOf(DiscoveredTarget("lib/a.dart", listOf(test))), emptyList())

    private object NoRuns : RunHistory {
        override val entries: List<HistoryEntry> = emptyList()
        override fun report(entry: HistoryEntry): MutationReport = error("no runs")
    }

    private fun selection(
        capabilities: List<Capability> = listOf(Capability.AUDIT, Capability.IGNORES, Capability.MUTANT_TARGET, Capability.STABLE_IDS, Capability.FILE_TARGET),
        run: List<String> = listOf("x", "\${mutants}"),
        tests: List<RelatedTest> = listOf(test),
        unticked: Set<String> = emptySet(),
        running: Boolean = false,
        isRunning: () -> Boolean = { running },
    ): ExplorerSelection {
        val view = WorkspaceView("app", discovery, NoRuns, emptyMap(), running, Thresholds(), null)
        val node = ExplorerTarget("lib/a.dart", Staleness(StaleReason.SOURCE_CHANGED), ScoreLabel("-", null), tests, null)
        return ExplorerSelection("app", Path.of("ws").toAbsolutePath(), Adapter(run = run, capabilities = capabilities), view, node, unticked, isRunning)
    }

    @Test
    fun `the run gate asks the live state, not the loaded view`() {
        assertNull(selection(running = true, isRunning = { false }).runDisabledReason)
        assertEquals("A run is already in progress in this workspace", selection(running = false, isRunning = { true }).runDisabledReason)
    }

    private fun survivors() = SurvivorList(null, null, null, listOf(SurvivorRow("lib/a.dart", "lib/a.dart", "m1", 1, 1, "M", "a", "b", false, null)))

    @Test
    fun `run gives the settings of the selection, or none when every test is unticked`() {
        assertEquals("lib/a.dart", selection().run()?.target)
        assertNull(selection(unticked = setOf("test/a_test.dart")).run())
    }

    @Test
    fun `run is disabled with a sentence for no related tests, all unticked and a run in progress`() {
        assertNull(selection().runDisabledReason)
        assertTrue("no related tests" in selection(tests = emptyList()).runDisabledReason.orEmpty())
        assertTrue("Tick" in selection(unticked = setOf("test/a_test.dart")).runDisabledReason.orEmpty())
        assertEquals("A run is already in progress in this workspace", selection(running = true).runDisabledReason)
        assertEquals("Select a folder or file to run", ExplorerSelection.disabledReason(ExplorerSelection.RunState(false, 0, 0)))
    }

    @Test
    fun `audit follows the audit and ignores capabilities, never the rerun ones`() {
        val plan = selection(capabilities = listOf(Capability.AUDIT, Capability.IGNORES)).audit()
        assertEquals(true, plan.settings?.audit)
        assertTrue(selection(capabilities = listOf(Capability.AUDIT)).let { !it.auditOffered && it.audit().settings == null })
        assertNotNull(selection(running = true).audit().disabledReason)
    }

    @Test
    fun `run survivors goes by ids with mutants in the argv and by files without them`() {
        val byIds = selection().survivorRun(survivors()) { true }
        val byFiles = selection(run = listOf("x")).survivorRun(survivors()) { true }

        assertEquals("m1", byIds.settings?.mutants)
        assertNull(byFiles.settings?.mutants)
        assertNotNull(byFiles.settings)
        assertNotNull(selection(running = true).survivorRun(survivors()) { true }.disabledReason)
    }

    @Test
    fun `re-run this mutant needs only mutantTarget and is disabled while a run is in progress`() {
        val row = survivors().rows.single()
        val covering = listOf(pl.rynasiewicz.mutationtesting.console.RelatedTest("test/a_test.dart", "t", 1, true))
        val single = selection(capabilities = listOf(Capability.MUTANT_TARGET), run = listOf("x"))

        assertTrue(single.rerun(row, survivors(), covering, unsaved = false) { true } is RerunPlan.Mutant)
        assertFalse(selection(running = true).rerun(row, survivors(), covering, unsaved = false) { true } is RerunPlan.Mutant)
    }
}
