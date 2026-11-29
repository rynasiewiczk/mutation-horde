package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutationReport
import java.time.ZoneOffset

class SnapshotHistoryTest {
    private val parsed = mutableListOf<String>()
    private var loads = 0
    private val older = HistoryEntry(runId = "r1", report = "r1.json", target = "lib/a.dart", finishedAtMillis = 1)
    private val newer = HistoryEntry(runId = "r2", report = "r2.json", target = "lib/a.dart", finishedAtMillis = 2)

    private fun snapshot(vararg entries: HistoryEntry) = SnapshotHistory({ loads++; entries.toList() }) { e ->
        parsed += e.report
        MutationReport.read(ProtocolFixtures.report("2", ProtocolFixtures.mutant("1", 1, "Survived")))
    }

    @Test
    fun `a report is parsed once however many nodes ask`() {
        val history = snapshot(newer, older)
        val first = history.report(newer)
        repeat(5) { assertSame(first, history.report(newer)) }
        history.report(older)
        assertEquals(listOf("r2.json", "r1.json"), parsed)
    }

    @Test
    fun `entries are read once and target resolution and the survivors list share that snapshot`() {
        val history = snapshot(newer, older)
        repeat(3) { history.entries }
        RunResolver.resolve(history, history.entries, "lib/a.dart", null)
        val list = ExplorerSurvivors.rows(history, "lib/a.dart", null, ZoneOffset.UTC)
        assertEquals("r2", list.entry!!.runId)
        assertEquals(1, loads)
        assertEquals(1, parsed.count { it == "r2.json" })
    }

    @Test
    fun `a new snapshot sees newer runs`() {
        snapshot(older).entries
        assertEquals(2, snapshot(newer, older).entries.size)
        assertEquals(2, loads)
    }
}
