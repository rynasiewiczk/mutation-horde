package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutationReport

class TargetRunsTest {
    private val file = ProtocolFixtures.FILE

    private class FakeHistory(val runs: List<HistoryEntry>) : RunHistory {
        override val entries get() = runs.sortedByDescending { it.finishedAtMillis }
        override fun report(entry: HistoryEntry): MutationReport = MutationReport.read(ProtocolFixtures.report("2"))
    }

    private fun entry(id: String, at: Long, vararg flags: String) = HistoryEntry(
        runId = id, target = file, finishedAtMillis = at,
        sampled = "sampled" in flags, testsRestricted = "narrowed" in flags, subset = "subset" in flags,
        audit = "audit" in flags, partialRun = "partialRun" in flags,
    )

    private fun runs(vararg entries: HistoryEntry) = TargetRuns.of(FakeHistory(entries.toList()), file, null)

    @Test
    fun `each field picks by its own filter on a history of a full, a sampled, a narrowed, a partial and an audit run`() {
        val full = entry("full", 1)
        val sampled = entry("sampled", 2, "sampled")
        val narrowed = entry("narrowed", 3, "narrowed")
        val partial = entry("partial", 4, "partialRun")
        val audit = entry("audit", 5, "audit")

        val r = runs(full, sampled, narrowed, partial, audit)

        assertEquals("narrowed", r.shown?.runId)
        assertEquals("full", r.full?.runId)
        assertEquals("sampled", r.usable?.runId)
        assertEquals("full", r.counted?.runId)
        assertEquals("partial", r.partial?.runId)
        assertEquals("audit", r.audit?.runId)
        assertEquals("full", r.survivors?.runId)
    }

    @Test
    fun `a subset run is not shown, an audit run is not a partial one`() {
        val r = runs(entry("subset", 2, "subset"), entry("audit", 3, "audit"))

        assertNull(r.shown)
        assertEquals("subset", r.partial?.runId)
        assertEquals("audit", r.audit?.runId)
    }

    @Test
    fun `the last report is the shown run, and a path with no run has none of them`() {
        val r = runs(entry("a", 1), entry("b", 2))
        assertEquals("b", r.shown?.runId)

        val empty = runs()
        listOf(empty.shown, empty.full, empty.usable, empty.partial, empty.audit, empty.survivors, empty.counted).forEach { assertNull(it) }
    }
}
