package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.console.OpenReport
import pl.rynasiewicz.mutationtesting.console.OpenedReport
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutationReport
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset

class ExplorerLastReportTest {
    @TempDir
    lateinit var dir: Path

    private val report = MutationReport.read(ProtocolFixtures.report("2"))

    private class FakeHistory(val runs: List<HistoryEntry>, val report: MutationReport) : RunHistory {
        override val entries get() = runs.sortedByDescending { it.runId }
        override fun report(entry: HistoryEntry) = report
    }

    private fun entry(runId: String, target: String, subset: Boolean = false) = HistoryEntry(
        runId = runId,
        target = target,
        report = "$runId.json",
        subset = subset,
        finishedAtMillis = Instant.parse("2026-11-05T10:30:00Z").toEpochMilli(),
    )

    private fun of(path: String, vararg runs: HistoryEntry) =
        ExplorerLastReport.of(FakeHistory(runs.toList(), report), path, null, dir, "app", ZoneOffset.UTC)

    @Test
    fun `the resolved entry's stored report file, labelled with that run`() {
        val last = of("lib/a.dart", entry("r1", "lib/a.dart"), entry("r2", "lib/a.dart"))!!
        assertEquals(dir.resolve("r2.json"), last.file)
        assertEquals("run r2 · 2026-11-05 10:30 (app)", last.name)
    }

    @Test
    fun `a subset rerun is never the one opened`() {
        val last = of("lib/a.dart", entry("r1", "lib/a.dart"), entry("r2", "lib/a.dart", subset = true))!!
        assertEquals(dir.resolve("r1.json"), last.file)
    }

    @Test
    fun `no run gives null, which disables the action`() {
        assertNull(of("lib/a.dart"))
        assertNull(of("lib/a.dart", entry("r1", "lib/other.dart")))
    }

    @Test
    fun `opening the stored report writes nothing into the history directory`() {
        val reports = dir.resolve("runs").also(Files::createDirectories)
        val file = reports.resolve("r1.json").also { Files.writeString(it, ConfigJson.mapper.writeValueAsString(ProtocolFixtures.report("2"))) }
        val before = Files.list(reports).use { it.toList() }.toSet()
        val workspace = Workspace(name = "app", storage = Storage(reports = "runs", reportName = "{runId}.json"))
        assertTrue(OpenReport.open(file, workspace, dir) is OpenedReport.Opened)
        assertEquals(before, Files.list(reports).use { it.toList() }.toSet())
    }
}
