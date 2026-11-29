package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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

    @Test
    fun `a resolved report whose file is missing disables the action instead of throwing`() {
        val state = ExplorerActionState.compute({ LastReport(dir.resolve("gone.json"), "run r1") }, Files::exists, emptyList()) { emptyList() }
        assertFalse(state.canOpenLastReport)
    }

    @Test
    fun `a report that exists enables the action`() {
        val file = Files.writeString(dir.resolve("r1.json"), "{}")
        val state = ExplorerActionState.compute({ LastReport(file, "run r1") }, Files::exists, emptyList()) { emptyList() }
        assertTrue(state.canOpenLastReport)
    }

    @Test
    fun `a loader that throws disables the action`() {
        val state = ExplorerActionState.compute({ error("unreadable history") }, { true }, emptyList()) { emptyList() }
        assertFalse(state.canOpenLastReport)
    }

    @Test
    fun `reading the cached state never calls the slow loader`() {
        var calls = 0
        val slowLoader = { calls++; Thread.sleep(50); LastReport(dir.resolve("r1.json"), "run r1") }
        val cache = ExplorerActionStateCache()
        val gen = cache.begin()
        cache.publish(gen, ExplorerActionState.compute(slowLoader, { true }, emptyList()) { emptyList() })
        assertEquals(1, calls)
        repeat(100) { assertTrue(cache.state.canOpenLastReport) }
        assertEquals(1, calls)
    }

    @Test
    fun `a stale result is discarded when a newer recompute has started`() {
        val cache = ExplorerActionStateCache()
        val old = cache.begin()
        val current = cache.begin()
        val enabled = ExplorerActionState(LastReport(dir.resolve("r1.json"), "run r1"))
        assertFalse(cache.publish(old, enabled))
        assertFalse(cache.state.canOpenLastReport)
        assertTrue(cache.publish(current, enabled))
        assertTrue(cache.state.canOpenLastReport)
    }

    @Test
    fun `starting a recompute clears the previous selection's state`() {
        val cache = ExplorerActionStateCache()
        cache.publish(cache.begin(), ExplorerActionState(LastReport(dir.resolve("r1.json"), "run r1")))
        cache.begin()
        assertEquals(ExplorerActionState.EMPTY, cache.state)
    }
}
