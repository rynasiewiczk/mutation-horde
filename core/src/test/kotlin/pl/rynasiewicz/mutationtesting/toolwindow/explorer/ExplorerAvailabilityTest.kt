package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.LocatedError
import pl.rynasiewicz.mutationtesting.config.MutationConfig
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.console.RelatedTest as CoveringTest
import pl.rynasiewicz.mutationtesting.controller.DepsCheck
import pl.rynasiewicz.mutationtesting.controller.StaleReason
import pl.rynasiewicz.mutationtesting.controller.Staleness
import pl.rynasiewicz.mutationtesting.discovery.DiscoveredTarget
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.RelatedTest
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.report.MutationReport
import java.nio.file.Path

class ExplorerAvailabilityTest {
    private val project = Path.of("proj").toAbsolutePath()
    private val test = RelatedTest("test/a_test.dart", listOf("import"))
    private val all = listOf(Capability.AUDIT, Capability.IGNORES, Capability.MUTANT_TARGET, Capability.STABLE_IDS, Capability.FILE_TARGET)

    private object NoRuns : RunHistory {
        override val entries: List<HistoryEntry> = emptyList()
        override fun report(entry: HistoryEntry): MutationReport = error("no runs")
    }

    /** Armed while a query runs: any read of the disk-backed hashes or dependency check from it fails the test. */
    private var armed = false

    private val forbidden = WorkspaceView(
        "app", Discovery(listOf(DiscoveredTarget("lib/a.dart", listOf(test))), emptyList()), NoRuns, emptyMap(), false, Thresholds(), null,
        sourceHashes = { if (armed) error("an availability query read file hashes") else emptyMap() },
        deps = { _ -> if (armed) error("an availability query read the dependency check") else DepsCheck(emptySet(), 0, { emptyList() }, { _, _ -> false }) },
    )

    private fun target(path: String = "lib/a.dart", reason: StaleReason = StaleReason.SOURCE_CHANGED, tests: List<RelatedTest> = listOf(test), key: String? = null) =
        ExplorerTarget(path, Staleness(reason), ScoreLabel("-", null), tests, null, dismissKey = key)

    private fun session(
        capabilities: List<Capability> = all,
        run: List<String> = listOf("x", "\${mutants}"),
        trusted: Boolean = true,
        errors: List<LocatedError> = emptyList(),
        refusal: String? = null,
        hasConfig: Boolean = true,
    ): ExplorerSession {
        val config = MutationConfig(workspaces = listOf(Workspace(name = "app", root = ".", adapter = Adapter(run = run, capabilities = capabilities))))
        return ExplorerSession(trusted, errors, refusal, null, config.takeIf { hasConfig }, listOf(forbidden), project)
    }

    private fun row(noCoverage: Boolean = false) = SurvivorRow("lib/a.dart", "lib/a.dart", "m1", 1, 1, "Mut", "a", "b", noCoverage, null)

    private fun query(
        node: ExplorerNode? = target(),
        row: SurvivorRow? = null,
        unticked: Set<String> = emptySet(),
        running: Boolean = false,
        state: ExplorerActionState = ExplorerActionState.EMPTY,
        survivors: SurvivorList = SurvivorList(null, null, null, listOfNotNull(row)),
    ) = ExplorerQuery(node?.let { ExplorerPick.Target("app", it) } ?: ExplorerPick.None, unticked, survivors, row, state) { running }

    private fun ExplorerSession.of(action: ExplorerAction, q: ExplorerQuery): Availability {
        armed = true
        try {
            return availability(action, q)
        } finally {
            armed = false
        }
    }

    private val none = query(node = null)
    private val noReason = "Select a folder or file to run"

    @Test
    fun `run and since-run are enabled with a reason when not`() {
        val s = session()
        for (a in listOf(ExplorerAction.RUN, ExplorerAction.RUN_SINCE)) {
            assertEquals(Availability(true, true, null), s.of(a, query()))
            assertEquals(Availability(true, false, noReason), s.of(a, none))
            assertEquals(Availability(true, false, "A run is already in progress in this workspace"), s.of(a, query(running = true)))
            assertEquals(Availability(true, false, "Tick at least one related test to run"), s.of(a, query(unticked = setOf("test/a_test.dart"))))
            assertEquals(
                Availability(true, false, "The selection has no related tests; add a test that covers it, then Refresh"),
                s.of(a, query(node = target(tests = emptyList()))),
            )
        }
    }

    @Test
    fun `a folder is selected like a file, a workspace root only for run outdated`() {
        val s = session()
        val folder = ExplorerFolder("lib", Staleness(StaleReason.FRESH), ScoreLabel("-", null), listOf(test), null, listOf(target()))
        assertTrue(s.of(ExplorerAction.RUN, query(node = folder)).enabled)
        val root = ExplorerQuery(ExplorerPick.Root("app", listOf(target())), emptySet(), SurvivorList(null, null, null, emptyList()), null, ExplorerActionState.EMPTY) { false }
        assertFalse(s.of(ExplorerAction.RUN, root).enabled)
        assertTrue(s.of(ExplorerAction.RUN_OUTDATED, root).enabled)
        assertFalse(s.of(ExplorerAction.COPY_PROMPT_TREE, root).enabled)
    }

    @Test
    fun `run outdated needs a file whose run is out of date and has no reason text`() {
        val s = session()
        assertEquals(Availability(true, true, null), s.of(ExplorerAction.RUN_OUTDATED, query()))
        assertFalse(s.of(ExplorerAction.RUN_OUTDATED, query(node = target(reason = StaleReason.FRESH))).enabled)
        assertFalse(s.of(ExplorerAction.RUN_OUTDATED, none).enabled)
        assertNull(s.of(ExplorerAction.RUN_OUTDATED, none).description)
    }

    @Test
    fun `audit ignores is shown by capability and enabled by the run gate`() {
        val full = session()
        assertEquals(Availability(true, true, AuditRun.DESCRIPTION), full.of(ExplorerAction.AUDIT_IGNORES, query()))
        assertEquals(Availability(true, false, "A run is already in progress in this workspace"), full.of(ExplorerAction.AUDIT_IGNORES, query(running = true)))
        val noAudit = session(capabilities = listOf(Capability.IGNORES)).of(ExplorerAction.AUDIT_IGNORES, query())
        assertEquals(Availability(false, false, "The adapter does not support audit runs"), noAudit)
        assertEquals(Availability(false, false, "The adapter does not support audit runs"), full.of(ExplorerAction.AUDIT_IGNORES, none))
    }

    @Test
    fun `run survivors carries its tooltip, and a file the pool found missing is skipped`() {
        val s = session()
        val rows = SurvivorList(null, null, null, listOf(row()))
        val ok = s.of(ExplorerAction.RUN_SURVIVORS, query(survivors = rows))
        assertTrue(ok.enabled)
        assertEquals("Rerun only the selection's surviving mutants from its last run: 1 mutants; the target is outdated, so some survivors may no longer exist", ok.description)
        val gone = s.of(ExplorerAction.RUN_SURVIVORS, query(survivors = rows, state = ExplorerActionState(existingFiles = emptySet())))
        assertEquals(Availability(true, false, "Nothing to rerun: every survivor's file was deleted"), gone)
        assertEquals("Nothing to rerun: No surviving mutants.", s.of(ExplorerAction.RUN_SURVIVORS, query()).description)
        assertEquals(noReason, s.of(ExplorerAction.RUN_SURVIVORS, none).description)
    }

    @Test
    fun `ignore and rerun depend on the row and the adapter, not on the run gate`() {
        val s = session()
        assertEquals(Availability(true, true, null), s.of(ExplorerAction.IGNORE, query(row = row())))
        assertEquals(Availability(false, false, null), s.of(ExplorerAction.IGNORE, query(row = row(noCoverage = true))))
        assertEquals(Availability(false, false, null), s.of(ExplorerAction.IGNORE, query()))
        assertEquals(Availability(false, false, null), session(capabilities = emptyList()).of(ExplorerAction.IGNORE, query(row = row())))
        assertEquals(Availability(true, true, null), s.of(ExplorerAction.RERUN_MUTANT, query(row = row(), running = true)))
        assertEquals(Availability(false, false, null), s.of(ExplorerAction.RERUN_MUTANT, query(row = row(noCoverage = true))))
        assertEquals(Availability(false, false, null), s.of(ExplorerAction.RERUN_MUTANT, query()))
    }

    @Test
    fun `menu actions follow the selection and the pooled action state`() {
        val s = session()
        val covering = listOf(CoveringTest("test/a_test.dart", "t", 1, true))
        val state = ExplorerActionState(lastReport = LastReport(project.resolve("r.json"), "run"), survivorTests = mapOf("m1" to covering))
        assertTrue(s.of(ExplorerAction.OPEN_SOURCE, none).enabled)
        assertTrue(s.of(ExplorerAction.COPY_PROMPT, none).enabled)
        assertFalse(s.of(ExplorerAction.COPY_PROMPT_TREE, none).enabled)
        assertTrue(s.of(ExplorerAction.COPY_PROMPT_TREE, query()).enabled)
        assertTrue(s.of(ExplorerAction.OPEN_TEST, query()).enabled)
        assertFalse(s.of(ExplorerAction.OPEN_TEST, query(node = target(reason = StaleReason.NO_RUN, tests = emptyList()))).enabled)
        assertTrue(s.of(ExplorerAction.OPEN_TEST, query(node = target(reason = StaleReason.FRESH, tests = emptyList()))).enabled)
        assertFalse(s.of(ExplorerAction.OPEN_LAST_REPORT, query()).enabled)
        assertTrue(s.of(ExplorerAction.OPEN_LAST_REPORT, query(state = state)).enabled)
        assertTrue(s.of(ExplorerAction.PER_TEST_VIEW, query(state = state)).enabled)
        assertFalse(s.of(ExplorerAction.SURVIVOR_OPEN_TEST, query(row = row())).enabled)
        assertTrue(s.of(ExplorerAction.SURVIVOR_OPEN_TEST, query(row = row(), state = state)).enabled)
        assertFalse(s.of(ExplorerAction.SHOW_DIFF, query()).enabled)
        assertTrue(s.of(ExplorerAction.SHOW_DIFF, query(row = row())).enabled)
        assertTrue(s.of(ExplorerAction.SURVIVOR_JUMP_TO_SOURCE, query(row = row())).enabled)
        assertFalse(s.of(ExplorerAction.DISMISS, query()).enabled)
        assertTrue(s.of(ExplorerAction.DISMISS, query(node = target(key = "k"))).enabled)
    }

    @Test
    fun `no query reads the disk for any action, selection or load state`() {
        val error = listOf(LocatedError("/", "bad", null))
        val scenarios = listOf(
            session(), session(trusted = false), session(errors = error, hasConfig = false), session(errors = error, refusal = "newer than this plugin", hasConfig = false),
            session(hasConfig = false), session(capabilities = emptyList()), session(run = listOf("x")),
        )
        val queries = listOf(
            none, query(), query(running = true), query(row = row()), query(row = row(noCoverage = true)),
            query(node = target(reason = StaleReason.FRESH)), query(unticked = setOf("test/a_test.dart")),
        )
        for (s in scenarios) for (q in queries) for (a in ExplorerAction.values()) {
            val answer = s.of(a, q)
            if (a == ExplorerAction.RUN && s.view("app") == null) assertEquals(noReason, answer.description, "nothing is selectable without a listed workspace")
        }
        // Targets are never listed before trust or without a config, so nothing is selectable: every run action says so.
        for (s in listOf(session(trusted = false), session(errors = error, hasConfig = false), session(errors = error, refusal = "newer than this plugin", hasConfig = false))) {
            assertEquals(Availability(true, false, noReason), s.of(ExplorerAction.RUN, query()))
        }
    }

    @Test
    fun `a result from an older selection is dropped`() {
        val cache = ExplorerActionStateCache()
        val first = cache.begin()
        val second = cache.begin()
        val stale = ExplorerActionState(lastReport = LastReport(project, "old"))
        assertFalse(cache.publish(first, stale))
        assertFalse(cache.state.canOpenLastReport)
        assertTrue(cache.publish(second, ExplorerActionState(existingFiles = setOf("a"))))
        assertEquals(setOf("a"), cache.state.existingFiles)
    }
}
