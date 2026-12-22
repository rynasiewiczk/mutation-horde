package pl.rynasiewicz.mutationtesting.history

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.Reconciler
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

/** ADR 0005 History: rows that cannot be used are skipped or discarded with a notice, and later rows still load. */
class HistoryLoadSkipTest {
    @TempDir
    lateinit var root: Path

    private var now = Instant.parse("2026-12-01T10:00:00Z")
    private val storage = Storage(reports = "runs", reportName = "{workspace}-{runId}.json", keepRuns = 2)
    private val store get() = HistoryStore(root, "app", storage) { now }

    private fun record(): HistoryEntry {
        val report = MutationReport.read(ProtocolFixtures.report("2"))
        val stored = store.record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, false, true, null, target = "lib")) as RecordResult.Stored
        now = now.plus(Duration.ofMinutes(1))
        return stored.entry
    }

    private fun entryFile(e: HistoryEntry): Path = root.resolve(e.report + HistoryStore.ENTRY_SUFFIX)

    @Test
    fun `a corrupt row is skipped with a notice and later rows still load`() {
        val first = record()
        Files.writeString(entryFile(first), "{ not json")
        val second = record()
        val load = store.load()
        assertEquals(listOf(second.runId), load.entries.map { it.runId })
        assertEquals(SkippedRow.Kind.CORRUPT, load.skipped.single().kind)
        assertTrue(load.problems.single().contains("unreadable"))
    }

    @Test
    fun `a row from a newer plugin is skipped, stays on disk untouched and is not a baseline`() {
        val first = record()
        val tree = ConfigJson.mapper.readTree(entryFile(first).toFile()) as com.fasterxml.jackson.databind.node.ObjectNode
        tree.put("entryVersion", BaselineRules.ENTRY_VERSION + 1).put("futureField", 1)
        val text = ConfigJson.mapper.writeValueAsString(tree)
        Files.writeString(entryFile(first), text)
        val second = record()
        val load = store.load()
        assertEquals(listOf(second.runId), load.entries.map { it.runId })
        assertEquals(SkippedRow.Kind.NEWER_PLUGIN, load.skipped.single().kind)
        assertEquals(text, Files.readString(entryFile(first)))
    }

    @Test
    fun `a newer-plugin row is not counted against retention and survives pruning`() {
        val first = record()
        val tree = ConfigJson.mapper.readTree(entryFile(first).toFile()) as com.fasterxml.jackson.databind.node.ObjectNode
        tree.put("entryVersion", BaselineRules.ENTRY_VERSION + 1)
        Files.writeString(entryFile(first), ConfigJson.mapper.writeValueAsString(tree))
        repeat(4) { record() }
        store.prune()
        assertTrue(Files.exists(entryFile(first)), "the newer row is never pruned")
        assertEquals(2, store.load().entries.size)
    }

    @Test
    fun `an unmigratable old-key entry is discarded with a fresh baseline notice`() {
        val first = record()
        val old = ConfigJson.mapper.readTree(entryFile(first).toFile()) as com.fasterxml.jackson.databind.node.ObjectNode
        old.put("stableIds", false).put("keyVersion", "")
        Files.writeString(entryFile(first), ConfigJson.mapper.writeValueAsString(old))
        Files.delete(root.resolve(first.report))
        val second = record()
        val load = store.load()
        assertEquals(listOf(second.runId), load.entries.map { it.runId })
        assertEquals(SkippedRow.Kind.UNMIGRATABLE, load.skipped.single().kind)
        assertTrue(load.problems.single().contains("fresh baseline"))
    }

    @Test
    fun `skipped rows keep their target when it can be read and have none when the file is unparseable`() {
        val newerRow = record()
        val tree = ConfigJson.mapper.readTree(entryFile(newerRow).toFile()) as com.fasterxml.jackson.databind.node.ObjectNode
        tree.put("entryVersion", BaselineRules.ENTRY_VERSION + 1)
        Files.writeString(entryFile(newerRow), ConfigJson.mapper.writeValueAsString(tree))
        val broken = record()
        Files.writeString(entryFile(broken), "{ not json")
        val old = record()
        val oldTree = ConfigJson.mapper.readTree(entryFile(old).toFile()) as com.fasterxml.jackson.databind.node.ObjectNode
        oldTree.put("stableIds", false).put("keyVersion", "")
        Files.writeString(entryFile(old), ConfigJson.mapper.writeValueAsString(oldTree))
        Files.delete(root.resolve(old.report))
        val byKind = store.load().skipped.associate { it.kind to it.target }
        assertEquals("lib", byKind[SkippedRow.Kind.NEWER_PLUGIN])
        assertEquals(null, byKind[SkippedRow.Kind.CORRUPT])
        assertEquals("lib", byKind[SkippedRow.Kind.UNMIGRATABLE])
    }
}
