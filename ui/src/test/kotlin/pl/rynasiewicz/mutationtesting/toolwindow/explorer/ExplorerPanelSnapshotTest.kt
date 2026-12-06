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
        assertEquals(1, Regex("""\n\s+@Volatile""").findAll(source).count(), "no other volatile load field")
        for (stale in listOf("private var loaded", "private var updateNotice", "private var firstRun", "private data class Loaded")) {
            assertTrue(stale !in source, "$stale was replaced by the session")
        }
    }

    @Test
    fun `load writes the session exactly once, after every read it needs`() {
        val load = source.substringAfter("private fun load(): List<ExplorerRoot> {").substringBefore("/** One view per workspace")
        assertEquals(1, Regex("""\bsession\s*=""").findAll(load).count())
        assertTrue(load.indexOf("loadViews(") < load.indexOf("session ="))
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
