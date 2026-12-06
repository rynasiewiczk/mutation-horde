package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.IgnoreMarkerDialect
import pl.rynasiewicz.mutationtesting.config.LocatedError
import pl.rynasiewicz.mutationtesting.config.MarkerDescription
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.console.RerunCapabilities
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.controller.StaleReason
import pl.rynasiewicz.mutationtesting.controller.Staleness
import pl.rynasiewicz.mutationtesting.discovery.DiscoveredTarget
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.RelatedTest
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.report.MutationReport
import java.nio.file.Path

/**
 * Pins what the Explorer's actions decide today, read from the core calls the panel makes, so the move of those
 * decisions behind one module can be checked against it. Strings are compared verbatim.
 */
class ExplorerCharacterizationTest {
    private val test = RelatedTest("test/a_test.dart", listOf("import"))
    private val discovery = Discovery(listOf(DiscoveredTarget("lib/a.dart", listOf(test))), emptyList())
    private val all = listOf(Capability.AUDIT, Capability.IGNORES, Capability.MUTANT_TARGET, Capability.STABLE_IDS, Capability.FILE_TARGET)

    private object NoRuns : RunHistory {
        override val entries: List<HistoryEntry> = emptyList()
        override fun report(entry: HistoryEntry): MutationReport = error("no runs")
    }

    private fun selection(
        capabilities: List<Capability> = all,
        run: List<String> = listOf("x", "\${mutants}"),
        tests: List<RelatedTest> = listOf(test),
        unticked: Set<String> = emptySet(),
        running: Boolean = false,
        stale: StaleReason = StaleReason.SOURCE_CHANGED,
    ): ExplorerSelection {
        val view = WorkspaceView("app", discovery, NoRuns, emptyMap(), false, Thresholds(), null)
        val node = ExplorerTarget("lib/a.dart", Staleness(stale), ScoreLabel("-", null), tests, null)
        return ExplorerSelection("app", Path.of("ws").toAbsolutePath(), Adapter(run = run, capabilities = capabilities), view, node, unticked) { running }
    }

    private fun row(noCoverage: Boolean = false, id: String = "m1", file: String = "lib/a.dart") =
        SurvivorRow(file, file, id, 1, 1, "Mut", "a", "b", noCoverage, null)

    private fun list(vararg rows: SurvivorRow, entry: HistoryEntry? = null) = SurvivorList(entry, null, null, rows.toList())

    // Run gating: every reason, in the order the gate checks them.

    @Test
    fun `run reasons are the gate sentences in priority order`() {
        assertEquals("Select a folder or file to run", ExplorerSelection.disabledReason(ExplorerSelection.RunState(false, 0, 0)))
        assertEquals("A run is already in progress in this workspace", ExplorerSelection.disabledReason(ExplorerSelection.RunState(true, 0, 0, running = true)))
        assertEquals(
            "The selection has no related tests; add a test that covers it, then Refresh",
            selection(tests = emptyList()).runDisabledReason,
        )
        assertEquals("Tick at least one related test to run", selection(unticked = setOf("test/a_test.dart")).runDisabledReason)
        assertEquals("A run is already in progress in this workspace", selection(running = true).runDisabledReason)
        assertNull(selection().runDisabledReason)
    }

    @Test
    fun `run settings exist only when a ticked test would run`() {
        assertEquals("lib/a.dart", selection().run()?.target)
        assertEquals("app", selection().run()?.workspace)
        assertNull(selection(unticked = setOf("test/a_test.dart")).run())
        // The settings read the workspace's discovery, not the node's tests; only the reason reads the node's.
        assertNotNull(selection(tests = emptyList()).run())
    }

    // Audit Ignores: offered by capability, enabled by the run gate.

    @Test
    fun `audit plan is gated by capability before the run reason`() {
        val noAudit = selection(capabilities = listOf(Capability.IGNORES), running = true)
        assertFalse(noAudit.auditOffered)
        assertEquals(AuditRun.Plan(null, "The adapter does not support audit runs"), noAudit.audit())
        assertEquals(AuditRun.Plan(null, "A run is already in progress in this workspace"), selection(running = true).audit())
        assertEquals(true, selection().audit().settings?.audit)
        assertNull(selection().audit().disabledReason)
    }

    @Test
    fun `audit with no selection says the adapter cannot audit`() {
        val reason = ExplorerSelection.disabledReason(ExplorerSelection.RunState(false, 0, 0))
        assertEquals(AuditRun.Plan(null, "The adapter does not support audit runs"), AuditRun.plan(null, reason, emptySet()))
        assertFalse(AuditRun.offered(emptySet()))
    }

    // Run Survivors: the tooltip is the reason when disabled.

    @Test
    fun `survivor run plan names why it is disabled, verbatim`() {
        val rows = list(row())
        assertEquals("Nothing to rerun: No surviving mutants.", selection().survivorRun(list()) { true }.disabledReason)
        assertEquals("A run is already in progress in this workspace", selection(running = true).survivorRun(rows) { true }.disabledReason)
        assertEquals("Nothing to rerun: every survivor's file was deleted", selection().survivorRun(rows) { false }.disabledReason)
        assertEquals(
            "The adapter takes neither mutant ids nor a file target",
            selection(capabilities = emptyList(), run = listOf("x")).survivorRun(rows) { true }.disabledReason,
        )
        val plan = SurvivorRun.plan(rows, null, false, RerunCapabilities.of(null), null)
        assertEquals(SurvivorRun.Plan(null, "Select a folder or file to run", "Select a folder or file to run"), plan)
    }

    @Test
    fun `survivor run tooltip lists count, stale target and skipped files`() {
        val rows = list(row(), row(id = "m2", file = "lib/gone.dart"))
        val plan = selection(stale = StaleReason.SOURCE_CHANGED).survivorRun(rows) { it != "lib/gone.dart" }
        assertEquals("m1", plan.settings?.mutants)
        assertEquals(
            "Rerun only the selection's surviving mutants from its last run: 1 mutants; the target is outdated, so some survivors may no longer exist; skipped, file deleted: lib/gone.dart",
            plan.description,
        )
        assertEquals(
            "Rerun only the selection's surviving mutants from its last run: 1 mutants",
            selection(stale = StaleReason.FRESH).survivorRun(list(row())) { true }.description,
        )
    }

    @Test
    fun `survivor run goes by files without ids in the argv`() {
        val plan = selection(run = listOf("x")).survivorRun(list(row())) { true }
        assertNull(plan.settings?.mutants)
        assertEquals(
            "Rerun only the selection's surviving mutants from its last run: 1 files (all their mutants)",
            selection(run = listOf("x"), stale = StaleReason.FRESH).survivorRun(list(row())) { true }.description,
        )
    }

    // Run Outdated and the stale settings.

    @Test
    fun `stale settings join the paths of every file that needs a run`() {
        fun target(path: String, reason: StaleReason) = ExplorerTarget(path, Staleness(reason), ScoreLabel("-", null), listOf(test), null)
        val nodes = listOf(
            target("lib/a.dart", StaleReason.SOURCE_CHANGED),
            ExplorerFolder("lib/sub", Staleness(StaleReason.FRESH), ScoreLabel("-", null), listOf(test), null, listOf(target("lib/sub/b.dart", StaleReason.NO_RUN), target("lib/sub/c.dart", StaleReason.FRESH))),
        )
        val settings = ExplorerRunSettings.staleSettings("app", nodes)
        assertEquals("app", settings?.workspace)
        assertEquals("lib/a.dart,lib/sub/b.dart", settings?.target?.replace(" ", ""))
        assertNull(ExplorerRunSettings.staleSettings("app", listOf(target("lib/c.dart", StaleReason.FRESH))))
        assertNull(ExplorerRunSettings.staleSettings("app", emptyList()))
    }

    // Survivor rows: the pane lists only Survived and NoCoverage mutants (ExplorerSurvivors), so a row is one of those two;
    // the other statuses reach the pane only as a rerun result, which afterRerun maps for all of them.

    @Test
    fun `rerun is offered for a survivor row and not for one no test reached`() {
        assertTrue(SurvivorActions.rerunOffered(row()))
        assertFalse(SurvivorActions.rerunOffered(row(noCoverage = true)))
        assertFalse(SurvivorActions.rerunOffered(null))
        assertEquals(MutantStatus.Survived, SurvivorActions.status(row()))
        assertEquals(MutantStatus.NoCoverage, SurvivorActions.status(row(noCoverage = true)))
    }

    @Test
    fun `only a detected rerun result leaves the survivor list`() {
        val start = list(row())
        for (status in MutantStatus.values()) {
            val after = SurvivorActions.afterRerun(start, "m1", status)
            val leaves = status == MutantStatus.Killed || status == MutantStatus.Timeout
            assertEquals(if (leaves) 0 else 1, after.rows.size, status.name)
        }
        assertEquals(setOf(MutantStatus.Survived, MutantStatus.Timeout), pl.rynasiewicz.mutationtesting.console.RerunPlan.RERUNNABLE)
    }

    // Ignore...: dialect and capability.

    @Test
    fun `ignore is visible only with the ignores capability and a row some test reached`() {
        assertTrue(IgnoreMarker.visible(row(), setOf(Capability.IGNORES)))
        assertFalse(IgnoreMarker.visible(row(), emptySet()))
        assertFalse(IgnoreMarker.visible(row(noCoverage = true), setOf(Capability.IGNORES)))
        assertFalse(IgnoreMarker.visible(null, setOf(Capability.IGNORES)))
    }

    @Test
    fun `ignore availability reasons follow the dialect's filter source`() {
        val pit = MarkerDescription.of(IgnoreMarkerDialect.PIT)
        val stryker = MarkerDescription.of(IgnoreMarkerDialect.STRYKER)
        val strykerJs = MarkerDescription.of(IgnoreMarkerDialect.STRYKER_JS)
        assertNull(IgnoreMarker.unavailableReason(row(), IgnoreMarker.DEFAULT))
        assertNull(IgnoreMarker.unavailableReason(row(), pit))
        assertEquals("Mut", IgnoreMarker.filterFor(pit, row()))
        assertEquals(IgnoreMarker.blankMutator(), IgnoreMarker.unavailableReason(row().copy(mutator = ""), strykerJs))
        assertNull(IgnoreMarker.unavailableReason(row().copy(mutator = ""), pit))
        assertEquals(IgnoreMarker.forbidden("a,b"), IgnoreMarker.unavailableReason(row().copy(mutator = "a,b"), pit))
        assertEquals(IgnoreMarker.olderReport(), IgnoreMarker.unavailableReason(row(), stryker))
        assertEquals(IgnoreMarker.unknownMutator("Mut"), IgnoreMarker.unavailableReason(row().copy(markerFiltersReported = true), stryker))
        assertNull(IgnoreMarker.unavailableReason(row().copy(ignoreMarkerFilter = "Arithmetic"), stryker))
        assertEquals("Can't add an ignore marker: this report doesn't say how to mark mutants (it may come from an older version of the adapter)", IgnoreMarker.olderReport())
    }

    // Capabilities: rerun targeting.

    @Test
    fun `rerun capabilities come from the adapter's declared set and whether argv takes mutants`() {
        val withIds = RerunCapabilities.of(Adapter(run = listOf("x", "\${mutants}"), capabilities = all))
        val withoutArgv = RerunCapabilities.of(Adapter(run = listOf("x"), capabilities = all))
        assertTrue(withIds.byIds)
        assertFalse(withoutArgv.byIds)
        assertTrue(withoutArgv.singleMutant)
        assertTrue(withoutArgv.fileTarget)
        val none = RerunCapabilities.of(null)
        assertFalse(none.singleMutant)
        assertFalse(none.fileTarget)
    }

    // First-run states the actions' availability is read beside.

    @Test
    fun `untrusted, config error and version refusal each give their own first-run state`() {
        fun state(loaded: FirstRunView.Loaded) = FirstRunView.of(FirstRunView.Inputs(Path.of("."), loaded, rootsEmpty = true, searching = false))?.state
        val error = listOf(LocatedError("/", "bad value", null))
        assertEquals(FirstRunView.State.UNTRUSTED, state(FirstRunView.Loaded(false, emptyList(), null, null, false)))
        assertEquals(FirstRunView.State.CONFIG_ERRORS, state(FirstRunView.Loaded(true, error, null, null, false)))
        assertEquals(FirstRunView.State.NEWER_CONFIG, state(FirstRunView.Loaded(true, error, "version 9 is newer than this plugin", null, false)))
        assertEquals(FirstRunView.State.NO_CONFIG, state(FirstRunView.Loaded(true, listOf(LocatedError("/", "No .mutation-controller.json in x", null)), null, null, false)))
        assertFalse(FirstRunView.listsTargets(trusted = false, hasConfig = true))
        assertFalse(FirstRunView.listsTargets(trusted = true, hasConfig = false))
        assertTrue(FirstRunView.listsTargets(trusted = true, hasConfig = true))
    }
}
