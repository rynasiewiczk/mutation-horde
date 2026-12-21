package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.console.RelatedTest as CoveringTest
import pl.rynasiewicz.mutationtesting.config.LocatedError
import pl.rynasiewicz.mutationtesting.config.MutationConfig
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.discovery.DiscoveredTarget
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.RelatedTest
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.report.MutationReport
import java.nio.file.Path

class ExplorerSessionTest {
    private val project = Path.of("proj").toAbsolutePath()
    private val test = RelatedTest("test/a_test.dart", listOf("import"))

    private object NoRuns : RunHistory {
        override val entries: List<HistoryEntry> = emptyList()
        override fun report(entry: HistoryEntry): MutationReport = error("no runs")
    }

    private fun view(name: String, vararg paths: String) =
        WorkspaceView(name, Discovery(paths.map { DiscoveredTarget(it, listOf(test)) }, emptyList()), NoRuns, emptyMap(), false, Thresholds(), null)

    private fun config(vararg names: String) =
        MutationConfig(workspaces = names.map { Workspace(name = it, root = ".", adapter = Adapter(run = listOf("x"))) })

    private fun session(
        views: List<WorkspaceView>,
        config: MutationConfig? = config(*views.map { it.name }.toTypedArray()),
        trusted: Boolean = true,
        errors: List<LocatedError> = emptyList(),
        refusal: String? = null,
        notice: String? = null,
    ) = ExplorerSession(trusted, errors, refusal, notice, config, views, project)

    private fun firstRun(s: ExplorerSession, searching: Boolean = false) =
        FirstRunView.of(FirstRunView.Inputs(project, s.firstRun, s.roots.isEmpty(), searching))

    @Test
    fun `with no runs the roots list the workspace and no first-run text replaces the tree`() {
        val s = session(listOf(view("app", "lib/a.dart")))
        assertEquals(listOf("app"), s.roots.map { it.workspace })
        assertNull(firstRun(s))
        assertFalse(s.firstRun.hasRuns)
    }

    @Test
    fun `one workspace and many workspaces give one root each, in order`() {
        assertEquals(listOf("app"), session(listOf(view("app", "lib/a.dart"))).roots.map { it.workspace })
        val many = session(listOf(view("app", "lib/a.dart"), view("web", "lib/b.dart")))
        assertEquals(listOf("app", "web"), many.roots.map { it.workspace })
        assertEquals(listOf("lib/b.dart"), many.roots[1].targets.map { it.path })
        assertEquals("web", many.view("web")?.name)
        assertNull(many.view("none"))
    }

    @Test
    fun `untrusted lists no targets, whatever the config holds`() {
        val s = session(listOf(view("app", "lib/a.dart")), trusted = false)
        assertTrue(s.roots.isEmpty())
        assertEquals(FirstRunView.State.UNTRUSTED, firstRun(s)?.state)
        assertNull(s.view("app"))
    }

    @Test
    fun `a config error gives the config-errors view and a newer config the version-refusal one`() {
        val error = listOf(LocatedError("/", "bad value", null))
        val broken = session(emptyList(), config = null, errors = error)
        assertTrue(broken.roots.isEmpty())
        assertEquals(FirstRunView.State.CONFIG_ERRORS, firstRun(broken)?.state)
        val newer = session(emptyList(), config = null, errors = error, refusal = "version 9 is newer than this plugin")
        assertEquals(FirstRunView.State.NEWER_CONFIG, firstRun(newer)?.state)
    }

    @Test
    fun `the whole load is one value, so a reader never sees trust from one load and roots from another`() {
        val s = session(listOf(view("app", "lib/a.dart")), notice = "update available")
        assertEquals("update available", s.updateNotice)
        assertTrue(s.firstRun.trusted)
        assertEquals(s.roots, ExplorerModel.roots(listOf(view("app", "lib/a.dart"))))
    }

    @Test
    fun `new dismissals re-badge the roots and keep everything else`() {
        val s = session(listOf(view("app", "lib/a.dart")), notice = "n")
        val after = s.withDismissed { setOf("k-$it") }
        assertEquals(setOf("k-app"), after.view("app")?.dismissed)
        assertEquals("n", after.updateNotice)
        assertEquals(after.roots, ExplorerModel.roots(listOf(view("app", "lib/a.dart").copy(dismissed = setOf("k-app")))))
        assertEquals(emptySet<String>(), s.view("app")?.dismissed)
    }

    @Test
    fun `the snapshot carries no function of its own, the I-O-backed ones are named WorkspaceView fields`() {
        val fields = ExplorerSession::class.java.declaredFields
        assertFalse(fields.any { Function::class.java.isAssignableFrom(it.type) })
        assertFalse(fields.any { it.type.name.startsWith("com.intellij") })
        assertEquals(setOf("sourceHashes", "deps"), WorkspaceView::class.java.declaredFields.filter { Function::class.java.isAssignableFrom(it.type) }.map { it.name }.toSet())
    }

    @Test
    fun `workspace lookups come from the loaded config`() {
        val s = session(listOf(view("app", "lib/a.dart")))
        assertEquals("app", s.workspace("app")?.name)
        assertEquals(listOf("x"), s.adapterOf("app")?.run)
        assertNull(s.adapterOf("none"))
        assertEquals(project, s.workspaceRoot("app"))
    }

    @Test
    fun `before the first load the session claims nothing`() {
        val empty = ExplorerSession.empty(project)
        assertEquals(FirstRunView.Loaded.NONE, empty.firstRun)
        assertTrue(empty.roots.isEmpty())
        assertNull(empty.updateNotice)
    }

    private fun targetNode() = ExplorerTarget("lib/a.dart", pl.rynasiewicz.mutationtesting.controller.Staleness(pl.rynasiewicz.mutationtesting.controller.StaleReason.SOURCE_CHANGED), ScoreLabel("-", null), listOf(test), null)

    private fun rerunQuery(running: Boolean = false, problem: pl.rynasiewicz.mutationtesting.controller.SetupProblem? = null) = ExplorerQuery(
        ExplorerPick.Target("app", targetNode()), emptySet(), SurvivorList(null, null, null, emptyList()), null,
        ExplorerActionState(survivorTests = mapOf("m1" to listOf(CoveringTest("test/a_test.dart", "t", 1, true)))), problem,
    ) { running }

    private fun survivor(noCoverage: Boolean = false) = SurvivorRow("lib/a.dart", "lib/a.dart", "m1", 1, 1, "Mut", "a", "b", noCoverage, null)

    private fun rerunSession() = session(
        listOf(view("app", "lib/a.dart")),
        config = MutationConfig(workspaces = listOf(Workspace(name = "app", root = ".", adapter = Adapter(
            run = listOf("x", "\${mutants}"),
            capabilities = listOf(pl.rynasiewicz.mutationtesting.config.Capability.MUTANT_TARGET, pl.rynasiewicz.mutationtesting.config.Capability.STABLE_IDS),
        )))),
    )

    @Test
    fun `a survivor rerun launches one mutant in its workspace`() {
        val launch = rerunSession().rerun(rerunQuery(), survivor(), unsaved = false) { true }
        val settings = (launch as ExplorerRerunLaunch.Launch).settings
        assertEquals("app", settings.workspace)
        assertEquals("m1", settings.mutants)
        assertEquals("lib/a.dart", settings.target)
    }

    @Test
    fun `a rerun is refused with the plan's reason while a run is going, for unsaved edits and when the file is gone`() {
        val s = rerunSession()
        assertEquals(ExplorerRerunLaunch.Refused("Cannot re-run this mutant: ${ExplorerSelection.RUN_IN_PROGRESS}"), s.rerun(rerunQuery(running = true), survivor(), false) { true })
        assertTrue(s.rerun(rerunQuery(), survivor(), unsaved = true) { true } is ExplorerRerunLaunch.Refused)
        assertTrue(s.rerun(rerunQuery(), survivor(), unsaved = false) { false } is ExplorerRerunLaunch.Refused)
    }

    @Test
    fun `a standing setup problem disables Run with the fix-first tooltip`() {
        val problem = pl.rynasiewicz.mutationtesting.controller.SetupProblem.parse(listOf("BROKEN_INSTALL: S is incomplete (missing semver). d. Fix: npm ci"))!!
        val blocked = ExplorerQuery(ExplorerPick.None, emptySet(), SurvivorList(null, null, null, emptyList()), null, ExplorerActionState.EMPTY, problem) { false }
        val s = rerunSession()
        assertEquals("Fix the setup first", s.runReason(blocked))
        assertEquals(Availability(true, false, "Fix the setup first"), s.availability(ExplorerAction.RUN, blocked))
        assertEquals(Availability(true, false, "Fix the setup first"), s.availability(ExplorerAction.RUN_OUTDATED, blocked))
        assertNull(s.staleSettings(blocked))
        assertNull(s.auditPlan(blocked).settings)
        assertNull(s.survivorRunPlan(blocked) { true }.settings)
        assertEquals(ExplorerRerunLaunch.Refused("Cannot re-run this mutant: Fix the setup first"), s.rerun(rerunQuery(problem = problem), survivor(), false) { true })
        assertFalse(s.availability(ExplorerAction.RERUN_MUTANT, rerunQuery(problem = problem)).enabled)
    }

    @Test
    fun `a rerun with nothing selected is not launched`() {
        val none = ExplorerQuery(ExplorerPick.None, emptySet(), SurvivorList(null, null, null, emptyList()), null, ExplorerActionState.EMPTY) { false }
        assertEquals(ExplorerRerunLaunch.NotSelected, rerunSession().rerun(none, survivor(), false) { true })
    }

    @Test
    fun `the session's plans equal the selection's own for the same inputs, narrowed and stale included`() {
        val s = rerunSession()
        val q = rerunQuery()
        val selection = s.selection(q)!!
        assertEquals(selection.run(), s.runSettings(q))
        assertEquals(selection.audit(), s.auditPlan(q))
        assertEquals(selection.survivorRun(q.survivors) { true }, s.survivorRunPlan(q) { true })
        assertEquals("lib/a.dart", s.staleSettings(q)?.target)
        val narrowed = ExplorerQuery(q.pick, setOf("test/a_test.dart"), q.survivors, null, q.actionState) { false }
        assertNull(s.runSettings(narrowed))
        assertEquals(s.selection(narrowed)!!.runDisabledReason, s.runReason(narrowed))
    }

    /** A history that reads fine until [damaged] is set, so the session builds and the survivor read then fails. */
    private class Cancelled : Exception("cancelled")

    private class Damageable : RunHistory {
        var damaged = false
        override val entries: List<HistoryEntry> get() = if (damaged) throw Cancelled() else emptyList()
        override fun report(entry: HistoryEntry): MutationReport = error("damaged")
    }

    private fun sessionOver(history: RunHistory) = session(
        listOf(WorkspaceView("app", Discovery(listOf(DiscoveredTarget("lib/a.dart", listOf(test))), emptyList()), history, emptyMap(), false, Thresholds(), null)),
        config = MutationConfig(workspaces = listOf(Workspace(name = "app", root = ".", adapter = Adapter(run = listOf("x")), storage = pl.rynasiewicz.mutationtesting.config.Storage(reports = "reports")))),
    )

    @Test
    fun `survivors of a target with no run say it never ran and have no audit pane`() {
        val read = rerunSession().survivorsFor("app", "lib/a.dart", { true })
        assertEquals(ExplorerSurvivors.NO_RUN, read.list.note)
        assertNull(read.audit)
    }

    @Test
    fun `an unreadable history gives the unreadable list and audit note, and a cancellation is not swallowed`() {
        val history = Damageable()
        val broken = sessionOver(history)
        history.damaged = true
        // The list read swallows every failure; the audit read swallows all but the ones the host calls a cancellation.
        val read = broken.survivorsFor("app", "lib/a.dart", { true })
        assertEquals(ExplorerSurvivors.UNREADABLE, read.list.note)
        assertEquals(AuditPane.unreadable(), read.audit)
        assertThrows(Cancelled::class.java) { broken.survivorsFor("app", "lib/a.dart", { true }, isCancellation = { it is Cancelled }) }
        assertEquals(AuditPane.unreadable(), broken.survivorsFor("app", "lib/a.dart", { true }, isCancellation = { false }).audit)
    }

    @Test
    fun `the survivors pane says what the list, selection and run reason say`() {
        val s = rerunSession()
        val noRun = SurvivorList(null, null, ExplorerSurvivors.NO_RUN, emptyList())
        val q = ExplorerQuery(ExplorerPick.Target("app", targetNode()), emptySet(), noRun, null, ExplorerActionState.EMPTY) { false }
        val pane = s.survivorsPane(q, null)
        assertEquals(EmptyText(ExplorerSurvivors.NO_RUN, RunLink.ENABLED, null), pane.empty)
        assertEquals("Survivors (0)", pane.header)
        assertNull(pane.headerTooltip)
        assertNull(pane.auditLines)
        val running = ExplorerQuery(q.pick, emptySet(), noRun, null, ExplorerActionState.EMPTY) { true }
        assertEquals(RunLink.DISABLED, s.survivorsPane(running, null).empty.runLink)
        val none = ExplorerQuery(ExplorerPick.None, emptySet(), noRun, null, ExplorerActionState.EMPTY) { false }
        val unselected = s.survivorsPane(none, null)
        assertEquals(ExplorerSurvivors.NO_SELECTION, unselected.empty.text)
        assertEquals("Survivors", unselected.header)
    }

    @Test
    fun `the audit pane lines are the summary, rows, more text and note in order`() {
        val model = AuditPane.Model("2 audited", listOf("a", "b"), 3, "note")
        val q = rerunQuery()
        val lines = rerunSession().survivorsPane(q, model).auditLines
        assertEquals(listOfNotNull(model.summary) + model.rows + listOfNotNull(model.moreText, model.note), lines)
    }

    @Test
    fun `the banner collapses warnings, keeps flaky apart and carries the update notice`() {
        val s = session(listOf(view("app", "lib/a.dart")), notice = "update available")
        val list = SurvivorList(null, null, null, emptyList(), warnings = listOf("w1", "w2", "update available"))
        val collapsed = s.banner(list, warningsExpanded = false, flakyExpanded = false)!!
        assertEquals("2 warnings", collapsed.summary)
        assertEquals("update available", collapsed.updateNotice)
        assertTrue(collapsed.details.isEmpty())
        assertEquals(listOf("w1", "w2"), s.banner(list, warningsExpanded = true, flakyExpanded = false)!!.details)
        assertNull(session(listOf(view("app", "lib/a.dart"))).banner(SurvivorList(null, null, null, emptyList()), false, false))
    }

    @Test
    fun `ignore is refused up front when the file changed or the marker cannot be written, else the dialog's marker and filter come back`() {
        val s = rerunSession()
        val row = survivor().copy(lineText = "a < b", ignoreTarget = IgnoreMarker.Target(1, null, null))
        val ok = s.ignore(rerunQuery(), row, "a < b" + System.lineSeparator())
        val marker = s.marker(rerunQuery())
        assertEquals(ExplorerIgnoreCheck.Ask(marker, IgnoreMarker.filterFor(marker, row), IgnoreMarker.unavailableReason(row, marker)), ok)
        assertNull((ok as ExplorerIgnoreCheck.Ask).unavailable)
        val stale = s.ignore(rerunQuery(), row, "something else" + System.lineSeparator())
        assertTrue(stale is ExplorerIgnoreCheck.Refused)
        assertTrue((stale as ExplorerIgnoreCheck.Refused).message.startsWith("lib/a.dart:1: "))
        assertTrue(stale.message.endsWith("."))
    }

    @Test
    fun `ignore is refused up front when the adapter's dialect gives no usable filter`() {
        val stryker = session(
            listOf(view("app", "lib/a.dart")),
            config = MutationConfig(workspaces = listOf(Workspace(name = "app", root = ".", adapter = Adapter(run = listOf("x"), ignoreMarkerDialect = pl.rynasiewicz.mutationtesting.config.IgnoreMarkerDialect.STRYKER)))),
        )
        val row = survivor().copy(lineText = "a < b", ignoreTarget = IgnoreMarker.Target(1, null, null))
        val refused = stryker.ignore(rerunQuery(), row, "a < b" + System.lineSeparator())
        assertEquals(ExplorerIgnoreCheck.Refused("lib/a.dart:1: ${IgnoreMarker.olderReport()}."), refused)
    }

    @Test
    fun `the banner keeps flaky tests out of the warnings count and lists them only when expanded`() {
        val s = session(listOf(view("app", "lib/a.dart")))
        val list = SurvivorList(null, null, null, emptyList(), warnings = listOf("w1"), flakyNames = listOf("t1", "t2"))
        val collapsed = s.banner(list, warningsExpanded = false, flakyExpanded = false)!!
        assertEquals("1 warning", collapsed.summary)
        assertTrue(collapsed.flakyLine!!.startsWith("2 flaky tests"))
        assertEquals("Show tests", collapsed.flakyToggle)
        assertTrue(collapsed.flakyDetails.isEmpty())
        val expanded = s.banner(list, warningsExpanded = false, flakyExpanded = true)!!
        assertEquals("Hide tests", expanded.flakyToggle)
        assertEquals(listOf("t1", "t2"), expanded.flakyDetails)
        val onlyFlaky = s.banner(SurvivorList(null, null, null, emptyList(), flakyNames = listOf("t1")), false, false)!!
        assertNull(onlyFlaky.summary)
        assertTrue(onlyFlaky.flakyLine!!.startsWith("1 flaky test"))
    }

    @Test
    fun `Run Survivors follows the existence check it is given, so a click can check the disk while enablement uses the cache`() {
        val s = rerunSession()
        val q = ExplorerQuery(ExplorerPick.Target("app", targetNode()), emptySet(), SurvivorList(null, null, null, listOf(survivor())), null, ExplorerActionState.EMPTY) { false }
        assertTrue(s.survivorRunPlan(q) { true }.settings != null)
        val gone = s.survivorRunPlan(q) { false }
        assertNull(gone.settings)
        assertEquals("Nothing to rerun: every survivor's file was deleted", gone.disabledReason)
    }
}
