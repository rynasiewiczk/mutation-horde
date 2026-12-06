package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** The panel has no headless tests, so how it publishes a load is pinned by a scan of its source. */
class ExplorerPanelSnapshotTest {
    private val source = Files.readString(Path.of("src/main/kotlin/pl/rynasiewicz/mutationtesting/toolwindow/explorer/ExplorerPanel.kt")).replace("\r\n", "\n")

    @Test
    fun `a load is published through one volatile session and nothing else carries load results`() {
        assertEquals(1, Regex("""@Volatile\s+private var session\b""").findAll(source).count())
        assertEquals(2, Regex("""\n\s+@Volatile""").findAll(source).count(), "the published session and the pending load only")
        for (stale in listOf("private var loaded =", "private var updateNotice", "private var firstRun", "private data class Loaded")) {
            assertTrue(stale !in source, "$stale was replaced by the session")
        }
    }

    @Test
    fun `load builds the session off the EDT and the EDT adopts it with the tree`() {
        val load = source.substringAfter("private fun load(): List<ExplorerRoot> {").substringBefore("/** One view per workspace")
        assertEquals(0, Regex("""\bsession\s*=""").findAll(load).count(), "load never writes the published session")
        assertEquals(1, Regex("""loadedSession\s*=\s*next""").findAll(load).count())
        assertTrue(load.indexOf("loadViews(") < load.indexOf("loadedSession ="))
        val adopt = source.substringAfter("state.onChange {").substringBefore("state.connect(")
        assertTrue("invokeLater" in adopt && Regex("""session\s*=\s*next""").containsMatchIn(adopt) && "show(next.roots)" in adopt)
        // Every write of the published session is on the EDT: the adoption and the dismissal re-badge.
        assertEquals(2, Regex("""(?<![\w.])session\s*=\s*(next|session\.withDismissed)""").findAll(source).count())
    }

    @Test
    fun `the Run Survivors click checks the disk, as it did before the session, while enablement reads only the cached answer`() {
        val plan = source.substringAfter("private fun survivorRunPlan(live: Boolean)").substringBefore("private fun staleSettings")
        assertTrue("q.actionState::fileExists" in plan, "enablement and tooltip use the pooled job's cached existence answer")
        assertTrue("Files.exists" in plan, "the click re-checks the survivors' files on disk")
        assertTrue("survivorRunPlan(live = true)" in source, "the click asks for the live plan")
        assertTrue("survivorRunPlan(live = false)" !in source && "present(e, ExplorerAction.RUN_SURVIVORS)" in source)
    }

    @Test
    fun `the panel asks the session what is enabled instead of deciding it`() {
        for (decision in listOf(
            "AuditRun.offered(", "IgnoreMarker.visible(", "IgnoreMarker.unavailableReason(row, selectedMarker", "SurvivorActions.rerunOffered(",
            "TestsChangedDismissal.keys(", "ExplorerSelection.disabledReason(", "fun runReason", "fun selectedCapabilities", "fun canOpenTest",
        )) {
            assertTrue(decision !in source, "$decision is a decision the session owns")
        }
        assertEquals(0, Regex("""override fun update\(e: AnActionEvent\) \{""").findAll(source.substringBefore("private fun action(")).count(), "every update() is a one-line ask")
    }
}
