package pl.rynasiewicz.mutationtesting.history

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigSchema
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.controller.AdapterEvent
import pl.rynasiewicz.mutationtesting.controller.AuditVerdict
import pl.rynasiewicz.mutationtesting.controller.Closures
import pl.rynasiewicz.mutationtesting.controller.FileMutant
import pl.rynasiewicz.mutationtesting.controller.MutantResult
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.Reconciler
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import kotlin.io.path.writeText

class HistoryStoreTest {
    @TempDir
    lateinit var root: Path

    private var now = Instant.parse("2026-10-29T10:00:00Z")
    private val storage = Storage(reports = "mutation-reports/runs", reportName = "{workspace}-{runId}.json")

    private fun store(workspace: String = "app", storage: Storage = this.storage) =
        HistoryStore(root.resolve(workspace), workspace, storage) { now }

    /** The key entries were stored under before [MutantKeys]. */
    private fun legacyMutantKey(mutant: FileMutant, stableIds: Boolean): String {
        val m = mutant.mutant
        if (stableIds) return "id:${m.id}"
        val l = m.location
        return "at:${mutant.file}:${l.start.line}:${l.start.column}-${l.end.line}:${l.end.column}|${m.mutatorName}|${m.replacement.orEmpty()}"
    }

    private fun report(vararg statuses: String) =
        MutationReport.read(ProtocolFixtures.report("2", *statuses.mapIndexed { i, s -> ProtocolFixtures.mutant("${i + 1}", i + 1, s) }.toTypedArray()))

    private fun record(store: HistoryStore, report: MutationReport = report("Killed", "Survived"), sampled: Boolean = false, stableIds: Boolean = true) =
        store.record(RunRecord(Reconciler.reconcile(emptyList(), report, sampled), report, invalid = false, stableIds = stableIds, sampleSize = if (sampled) 30 else null))
            .also { now = now.plus(Duration.ofMinutes(1)) }

    private fun recordFor(store: HistoryStore, report: MutationReport, audit: Boolean) =
        (store.record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, invalid = false, stableIds = true, sampleSize = null, target = "lib/a.dart", audit = audit)) as RecordResult.Stored).entry
            .also { now = now.plus(Duration.ofMinutes(1)) }

    private fun verdictReport(vararg verdicts: Pair<String, String?>) = MutationReport.read(
        ProtocolFixtures.report(
            "2",
            *verdicts.mapIndexed { i, (status, verdict) ->
                ProtocolFixtures.mutant("${i + 1}", i + 1, status).also { if (verdict != null) it.put("auditVerdict", verdict) }
            }.toTypedArray(),
        ),
    )

    @Test
    fun `audit verdicts round-trip through the entry, keyed like statuses`() {
        val store = store()
        val stored = recordFor(store, verdictReport("Killed" to "noLongerNeeded", "Survived" to "stillNeeded", "Survived" to null), audit = true)
        val expected = mapOf("id:1" to AuditVerdict.noLongerNeeded, "id:2" to AuditVerdict.stillNeeded)
        assertEquals(expected, stored.auditVerdicts)
        assertEquals(expected, store.load().entries.single().auditVerdicts)
    }

    @Test
    fun `a verdict on a non-audit run is not recorded`() {
        assertTrue(recordFor(store(), verdictReport("Killed" to "noLongerNeeded"), audit = false).auditVerdicts.isEmpty())
    }

    @Test
    fun `an entry written before verdicts existed still reads as an audit entry`() {
        val old = """{"runId":"r","workspace":"app","finishedAtMillis":1,"report":"r.json","audit":true}"""
        val entry = ConfigJson.mapper.readValue(old, HistoryEntry::class.java)
        assertTrue(entry.audit)
        assertTrue(entry.auditVerdicts.isEmpty())
        assertFalse(entry.scored)
    }

    @Test
    fun `import closure digests round-trip and an entry without them reads as none`() {
        val store = store()
        val report = report("Killed")
        val closures = mapOf("lib/a.dart" to "d1", "lib/b.dart" to "d2")
        store.record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, invalid = false, stableIds = true, sampleSize = null, closures = closures))
        val stored = store.load().entries.single()
        assertEquals(closures, stored.closureDigests)
        assertEquals(Closures.VERSION, stored.closureVersion)
        assertEquals(null, HistoryEntry().closureDigests)
        assertEquals("", HistoryEntry().closureVersion)
    }

    @Test
    fun `an entry written with closure maps still loads and reads as an older closure version`() {
        val mapper = pl.rynasiewicz.mutationtesting.config.ConfigJson.mapper
        val old = mapper.readTree(mapper.writeValueAsString(HistoryEntry(runId = "old"))) as com.fasterxml.jackson.databind.node.ObjectNode
        old.remove(listOf("closureDigests", "closureVersion"))
        old.putObject("closures").putObject("lib/a.dart").put("lib/a.dart", "h1")
        val loaded = mapper.readValue(mapper.writeValueAsString(old), HistoryEntry::class.java)
        assertEquals("old", loaded.runId)
        assertEquals(null, loaded.closureDigests)
        assertEquals("", loaded.closureVersion)
    }

    @Test
    fun `an audit run round-trips and is never the shown score, a staleness baseline or a run-to-run change`() {
        val store = store()
        val normal = recordFor(store, report("Survived", "Survived"), audit = false)
        val audit = recordFor(store, report("Killed", "Killed"), audit = true)
        assertTrue(store.load().entries.single { it.runId == audit.runId }.audit)
        assertFalse(store.load().entries.single { it.runId == normal.runId }.audit)
        assertEquals(normal.runId, store.lastScore()!!.runId)
        assertEquals(normal.runId, store.lastFor("lib/a.dart")!!.runId)
        assertEquals(normal.runId, store.lastFullFor("lib/a.dart")!!.runId)
        assertTrue(HistoryStore.changes(normal, audit).isEmpty())
        assertTrue(HistoryStore.changes(audit, normal).isEmpty())
        assertFalse(HistoryStore.changes(normal, audit.copy(audit = false)).isEmpty())
    }

    private fun fm(id: String, line: Int, replacement: String = "x") =
        FileMutant(ProtocolFixtures.FILE, MutantResult.fromJson(ProtocolFixtures.mutant(id, line, "Killed", replacement)))

    @Test
    fun `legacy keys are by id with stableIds, else by file, location, mutator and replacement`() {
        assertEquals(legacyMutantKey(fm("1", 1), stableIds = true), legacyMutantKey(fm("1", 5), stableIds = true))
        assertNotEquals(legacyMutantKey(fm("1", 1), stableIds = false), legacyMutantKey(fm("1", 2), stableIds = false))
        assertEquals(legacyMutantKey(fm("1", 1), stableIds = false), legacyMutantKey(fm("7", 1), stableIds = false))
        assertNotEquals(legacyMutantKey(fm("1", 1, "a"), false), legacyMutantKey(fm("2", 1, "b"), false))
    }

    private fun entryWith(older: MutantStatus, newer: MutantStatus): Pair<HistoryEntry, HistoryEntry> {
        val v = MutantKeys.VERSION
        return HistoryEntry(keyVersion = v, statuses = mapOf("k" to older)) to HistoryEntry(keyVersion = v, statuses = mapOf("k" to newer))
    }

    @Test
    fun `changes follows the status transition table for every pair`() {
        val detected = setOf(MutantStatus.Killed, MutantStatus.Timeout)
        val undetected = setOf(MutantStatus.Survived, MutantStatus.NoCoverage)
        val all = listOf(
            MutantStatus.Killed, MutantStatus.Survived, MutantStatus.NoCoverage, MutantStatus.Timeout,
            MutantStatus.CompileError, MutantStatus.RuntimeError, MutantStatus.Ignored,
        )
        for (from in all) for (to in all) {
            val (older, newer) = entryWith(from, to)
            val expected = when {
                from in undetected && to in detected -> mapOf("k" to Change.NEWLY_KILLED)
                from in detected && to in undetected -> mapOf("k" to Change.NEWLY_SURVIVED)
                else -> emptyMap()
            }
            assertEquals(expected, HistoryStore.changes(older, newer), "$from -> $to")
        }
    }

    @Test
    fun `a mutant absent from the previous run is new, not newly survived`() {
        val v = MutantKeys.VERSION
        val older = HistoryEntry(keyVersion = v, statuses = mapOf("a" to MutantStatus.Killed))
        val newer = HistoryEntry(keyVersion = v, statuses = mapOf("a" to MutantStatus.Killed, "b" to MutantStatus.Survived))
        assertEquals(emptyMap<String, Change>(), HistoryStore.changes(older, newer))
    }

    @Test
    fun `a position key is never joined across runs`() {
        val v = MutantKeys.VERSION
        val key = "$v:at:f:1:1|m|r"
        val older = HistoryEntry(keyVersion = v, statuses = mapOf(key to MutantStatus.Killed))
        val newer = HistoryEntry(keyVersion = v, statuses = mapOf(key to MutantStatus.Survived))
        assertEquals(emptyMap<String, Change>(), HistoryStore.changes(older, newer))
    }

    @Test
    fun `a new entry is stored with the composite key and the current key version`() {
        val report = report("Survived", "Killed")
        val entry = (record(store(), report, stableIds = false) as RecordResult.Stored).entry
        assertEquals(MutantKeys.VERSION, entry.keyVersion)
        val expected = MutantKeys.compute(report.mutants, report.files.mapValues { it.value.source }, false).map { it.key }
        assertEquals(expected.toSet(), entry.statuses.keys)
        assertTrue(entry.statuses.keys.all { it.startsWith("${MutantKeys.VERSION}:") })
    }

    /** Rewrites a stored entry as an older build wrote it: position keys and no key version. */
    private fun downgrade(store: HistoryStore, entry: HistoryEntry, report: MutationReport) {
        val old = entry.copy(keyVersion = "", statuses = report.mutants.associate { legacyMutantKey(it, false) to it.mutant.status })
        root.resolve("app").resolve(entry.report + HistoryStore.ENTRY_SUFFIX).writeText(ConfigJson.mapper.writeValueAsString(old))
    }

    @Test
    fun `an old position-keyed entry is re-keyed on load and compares against a new run`() {
        val store = store()
        val oldReport = report("Survived", "Killed")
        val oldEntry = (record(store, oldReport, stableIds = false) as RecordResult.Stored).entry
        downgrade(store, oldEntry, oldReport)
        record(store, report("Killed", "Survived"), stableIds = false)
        val (newer, older) = store.load().entries
        assertEquals(MutantKeys.VERSION, older.keyVersion)
        assertEquals(MutantKeys.VERSION, newer.keyVersion)
        assertEquals(newer.statuses.keys, older.statuses.keys)
        assertEquals(setOf(Change.NEWLY_KILLED, Change.NEWLY_SURVIVED), HistoryStore.changes(older, newer).values.toSet())
    }

    @Test
    fun `re-keying on load writes the entry back once, atomically, and a second load leaves it alone`() {
        val store = store()
        val oldReport = report("Survived", "Killed")
        val oldEntry = (record(store, oldReport, stableIds = false) as RecordResult.Stored).entry
        downgrade(store, oldEntry, oldReport)
        val dir = root.resolve("app")
        val file = dir.resolve(oldEntry.report + HistoryStore.ENTRY_SUFFIX)
        val first = store.load().entries.single()
        val stored = ConfigJson.mapper.readValue(file.toFile(), HistoryEntry::class.java)
        assertEquals(MutantKeys.VERSION, stored.keyVersion)
        assertEquals(first.statuses, stored.statuses)
        assertEquals(listOf(file.fileName.toString(), oldEntry.report).sorted(), Files.list(dir).use { s -> s.map { it.fileName.toString() }.toList() }.sorted())
        val written = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes::class.java).lastModifiedTime()
        val before = Files.readString(file)
        assertEquals(first, store.load().entries.single())
        assertEquals(before, Files.readString(file))
        assertEquals(written, Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes::class.java).lastModifiedTime())
    }

    @Test
    fun `an unreadable report during re-key leaves the stored entry file untouched`() {
        val store = store()
        val rep = report("Survived", "Killed")
        val entry = (record(store, rep, stableIds = false) as RecordResult.Stored).entry
        downgrade(store, entry, rep)
        val dir = root.resolve("app")
        dir.resolve(entry.report).writeText("not json")
        val file = dir.resolve(entry.report + HistoryStore.ENTRY_SUFFIX)
        val before = Files.readString(file)
        store.load()
        assertEquals(before, Files.readString(file))
        assertFalse(Files.exists(file.resolveSibling(file.fileName.toString() + ".tmp")))
    }

    @Test
    fun `a current-version entry is never rewritten on load`() {
        val store = store()
        val entry = (record(store, stableIds = false) as RecordResult.Stored).entry
        val file = root.resolve("app").resolve(entry.report + HistoryStore.ENTRY_SUFFIX)
        Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(1_000))
        store.load()
        assertEquals(1_000, Files.getLastModifiedTime(file).toMillis())
    }

    @Test
    fun `an old entry whose report file is missing keeps its keys and is excluded from comparison`() {
        val store = store()
        val oldReport = report("Survived", "Killed")
        val oldEntry = (record(store, oldReport, stableIds = false) as RecordResult.Stored).entry
        downgrade(store, oldEntry, oldReport)
        Files.delete(root.resolve("app").resolve(oldEntry.report))
        record(store, report("Killed", "Survived"), stableIds = false)
        val (newer, older) = store.load().entries
        assertEquals("", older.keyVersion)
        assertTrue(older.statuses.keys.all { it.startsWith("at:") })
        assertEquals(emptyMap<String, Change>(), HistoryStore.changes(older, newer))
    }

    @Test
    fun `a key version bump keeps every status because keys come from the report, not the stored keys`() {
        val store = store()
        val rep = report("Survived", "Killed", "Timeout")
        val entry = (record(store, rep, stableIds = false) as RecordResult.Stored).entry
        val stale = entry.copy(keyVersion = "v0", statuses = mapOf("v0:unrelated" to MutantStatus.NoCoverage))
        root.resolve("app").resolve(entry.report + HistoryStore.ENTRY_SUFFIX).writeText(ConfigJson.mapper.writeValueAsString(stale))
        val loaded = store.load().entries.single()
        val expected = MutantKeys.compute(rep.mutants, rep.files.mapValues { it.value.source }, false).map { it.key }
            .zip(rep.mutants.map { it.mutant.status }).toMap()
        assertEquals(expected, loaded.statuses)
        assertEquals(3, loaded.statuses.size)
        assertTrue(loaded.comparable)
    }

    @Test
    fun `mutants whose legacy keys collided each keep their own status`() {
        val store = store()
        val rep = MutationReport.read(ProtocolFixtures.report("2", ProtocolFixtures.mutant("1", 1, "Killed"), ProtocolFixtures.mutant("2", 1, "Survived")))
        assertEquals(legacyMutantKey(rep.mutants[0], false), legacyMutantKey(rep.mutants[1], false))
        val entry = (record(store, rep, stableIds = false) as RecordResult.Stored).entry
        downgrade(store, entry, rep)
        val loaded = store.load().entries.single()
        assertEquals(2, loaded.statuses.size)
        assertEquals(setOf(MutantStatus.Killed, MutantStatus.Survived), loaded.statuses.values.toSet())
    }

    @Test
    fun `an old entry whose report is unreadable is not comparable`() {
        val store = store()
        val rep = report("Survived", "Killed")
        val entry = (record(store, rep, stableIds = false) as RecordResult.Stored).entry
        downgrade(store, entry, rep)
        root.resolve("app").resolve(entry.report).writeText("not json")
        val loaded = store.load().entries.single()
        assertFalse(loaded.comparable)
        assertEquals("", loaded.keyVersion)
    }

    @Test
    fun `a leftover fixed-name temp file neither blocks the migration nor is touched`() {
        val store = store()
        val rep = report("Survived", "Killed")
        val entry = (record(store, rep, stableIds = false) as RecordResult.Stored).entry
        downgrade(store, entry, rep)
        val junk = root.resolve("app").resolve(entry.report + HistoryStore.ENTRY_SUFFIX + ".tmp").also { it.writeText("junk") }
        val load = store.load()
        assertEquals(MutantKeys.VERSION, load.entries.single().keyVersion)
        assertEquals(emptyList<String>(), load.problems)
        assertEquals("junk", Files.readString(junk))
        assertEquals(MutantKeys.VERSION, store.load().entries.single().keyVersion)
    }

    @Test
    fun `an entry deleted between the read and the write-back is not recreated`() {
        val store = store()
        val rep = report("Survived", "Killed")
        val entry = (record(store, rep, stableIds = false) as RecordResult.Stored).entry
        downgrade(store, entry, rep)
        val entryFile = root.resolve("app").resolve(entry.report + HistoryStore.ENTRY_SUFFIX)
        store.beforeWriteBack = { Files.delete(entryFile) }
        store.load()
        assertFalse(Files.exists(entryFile))
        assertEquals(emptyList<Path>(), Files.list(root.resolve("app")).use { it.filter { f -> f.fileName.toString().endsWith(".tmp") }.toList() })
    }

    @Test
    fun `a report deleted between the read and the write-back leaves the entry as stored`() {
        val store = store()
        val rep = report("Survived", "Killed")
        val entry = (record(store, rep, stableIds = false) as RecordResult.Stored).entry
        downgrade(store, entry, rep)
        val entryFile = root.resolve("app").resolve(entry.report + HistoryStore.ENTRY_SUFFIX)
        val before = Files.readString(entryFile)
        store.beforeWriteBack = { Files.delete(root.resolve("app").resolve(entry.report)) }
        store.load()
        assertEquals(before, Files.readString(entryFile))
    }

    @Test
    fun `an old stableIds entry needs no re-key and still compares`() {
        val store = store()
        val oldReport = report("Survived", "Killed")
        val oldEntry = (record(store, oldReport, stableIds = true) as RecordResult.Stored).entry
        root.resolve("app").resolve(oldEntry.report + HistoryStore.ENTRY_SUFFIX).writeText(ConfigJson.mapper.writeValueAsString(oldEntry.copy(keyVersion = "")))
        record(store, report("Killed", "Survived"), stableIds = true)
        val (newer, older) = store.load().entries
        assertEquals(setOf("id:1", "id:2"), older.statuses.keys)
        assertEquals(2, HistoryStore.changes(older, newer).size)
    }

    @Test
    fun `partial, invalid and unvalidated runs are not stored`() {
        val store = store()
        val report = report("Killed")
        val partial = Reconciler.reconcile(listOf(AdapterEvent.MutantStarted("1")), null, sampled = false)
        assertTrue(store.record(RunRecord(partial, null, invalid = false, stableIds = true, sampleSize = null)) is RecordResult.Skipped)
        val full = Reconciler.reconcile(emptyList(), report, sampled = false)
        assertTrue(store.record(RunRecord(full, report, invalid = true, stableIds = true, sampleSize = null)) is RecordResult.Skipped)
        assertTrue(store.record(RunRecord(full, null, invalid = false, stableIds = true, sampleSize = null)) is RecordResult.Skipped)
        assertEquals(emptyList<HistoryEntry>(), store.load().entries)
    }

    @Test
    fun `an adapter-reported partial run is stored but is never latest-full, the shown score or a staleness baseline`() {
        val store = store()
        val report = report("Killed", "Survived")
        val full = (store.record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, false, true, null, target = "lib")) as RecordResult.Stored).entry
        now = now.plus(Duration.ofMinutes(1))
        val partial = (store.record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, false, true, null, target = "lib", partialRun = true, partialReason = "red baseline")) as RecordResult.Stored).entry
        assertTrue(partial.partial)
        assertEquals("red baseline", store.load().entries.first { it.runId == partial.runId }.partialReason)
        val audited = (store.record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, false, true, null, target = "lib", audit = true, unaudited = 2)) as RecordResult.Stored).entry
        assertEquals(2, store.load().entries.first { it.runId == audited.runId }.unaudited)
        assertEquals(null, store.load().entries.first { it.runId == full.runId }.unaudited)
        assertEquals(full.runId, store.lastFullFor("lib")!!.runId)
        assertEquals(full.runId, store.lastScore()!!.runId)
        assertEquals(full.runId, store.lastFor("lib")!!.runId)
    }

    @Test
    fun `a partial run alone is not a shown score`() {
        val store = store()
        val report = report("Killed")
        store.record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, false, true, null, target = "lib", partialRun = true))
        assertEquals(null, store.lastScore())
        assertEquals(null, store.lastFullFor("lib"))
    }

    @Test
    fun `the stored report is the reconciled report, named by reportName`() {
        val report = report("Killed", "Survived")
        val entry = (record(store(), report) as RecordResult.Stored).entry
        assertEquals("app-${entry.runId}.json", entry.report)
        val stored = MutationReport.read(Files.readString(root.resolve("app").resolve(entry.report)))
        assertEquals(report.toJson(), stored.toJson())
    }

    @Test
    fun `keepRuns prunes, never the newest`() {
        val store = store(storage = storage.copy(keepRuns = 2))
        repeat(4) { record(store) }
        assertEquals(2, store.load().entries.size)
        assertEquals(4, Files.list(root.resolve("app")).use { it.count() }.toInt())
    }

    @Test
    fun `pruning keeps the newest full run of a target however many subset runs follow it`() {
        val store = store(storage = storage.copy(keepRuns = 2))
        val report = report("Killed", "Survived")
        val full = (store.record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, false, true, null, target = "lib")) as RecordResult.Stored).entry
        repeat(4) {
            now = now.plus(Duration.ofMinutes(1))
            store.record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, false, true, null, target = "lib", subset = true))
        }
        val kept = store.load().entries
        assertTrue(kept.any { it.runId == full.runId }, "the full run was pruned")
        assertEquals(3, kept.size)
        assertEquals(full.runId, store.lastFullFor("lib")?.runId)
    }

    @Test
    fun `keepDays prunes, never the newest`() {
        val store = store(storage = storage.copy(keepDays = 7))
        record(store)
        now = now.plus(Duration.ofDays(30))
        record(store)
        assertEquals(1, store.load().entries.size)
        now = now.plus(Duration.ofDays(30))
        store.prune()
        assertEquals(1, store.load().entries.size)
    }

    @Test
    fun `the stricter of keepRuns and keepDays wins`() {
        val byCount = store("a", storage.copy(keepRuns = 1, keepDays = 365))
        repeat(3) { record(byCount) }
        assertEquals(1, byCount.load().entries.size)
        val byAge = store("b", storage.copy(keepRuns = 50, keepDays = 1))
        record(byAge)
        now = now.plus(Duration.ofDays(3))
        record(byAge)
        assertEquals(1, byAge.load().entries.size)
    }

    @Test
    fun `pruning one workspace leaves another untouched`() {
        val app = store("app", storage.copy(keepRuns = 1))
        val other = store("plugin", storage.copy(keepRuns = 5))
        repeat(3) { record(other) }
        repeat(3) { record(app) }
        assertEquals(3, other.load().entries.size)
    }

    @Test
    fun `history survives a restart`() {
        record(store())
        assertEquals(1, store().load().entries.size)
    }

    @Test
    fun `a corrupt history file is reported and skipped`() {
        val store = store()
        record(store)
        root.resolve("app").resolve("broken.json" + HistoryStore.ENTRY_SUFFIX).writeText("{not json")
        val load = store.load()
        assertEquals(1, load.entries.size)
        assertTrue(load.problems.single().contains("broken"))
    }

    @Test
    fun `entries are newest first, past ten runs in one millisecond`() {
        val store = store()
        val ids = (1..12).map { (store.record(RunRecord(Reconciler.reconcile(emptyList(), report("Killed"), false), report("Killed"), false, true, null)) as RecordResult.Stored).entry.runId }
        now = now.plus(Duration.ofMinutes(1))
        val later = (record(store) as RecordResult.Stored).entry.runId
        assertEquals(listOf(later) + ids.reversed(), store.load().entries.map { it.runId })
    }

    @Test
    fun `a sampled run is labelled with its size and never hides a newer full run`() {
        val store = store()
        val sampled = (record(store, sampled = true) as RecordResult.Stored).entry
        assertTrue(sampled.sampled)
        assertEquals(30, sampled.sampleSize)
        record(store)
        assertEquals(false, store.lastScore()!!.sampled)
    }

    @Test
    fun `a newer sampled run is shown as the last score but never counts as the last full run`() {
        val store = store()
        val report = report("Killed", "Survived")
        val full = store.record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, false, true, null, target = "lib"))
        now = now.plus(Duration.ofMinutes(1))
        store.record(RunRecord(Reconciler.reconcile(emptyList(), report, true), report, false, true, 30, target = "lib"))
        assertEquals(true, store.lastFor("lib")!!.sampled)
        assertEquals((full as RecordResult.Stored).entry.runId, store.lastFullFor("lib")!!.runId)
    }

    @Test
    fun `a full run then a sampled run shows the full run with the sampled one beside it`() {
        val store = store()
        val full = (record(store) as RecordResult.Stored).entry
        val sampled = (record(store, sampled = true) as RecordResult.Stored).entry
        val shown = store.shownScore()!!
        assertEquals(full.runId, shown.entry.runId)
        assertEquals(sampled.runId, shown.sampledNewer!!.runId)
        assertEquals(full.runId, store.lastScore()!!.runId)
    }

    @Test
    fun `a sampled run alone is shown as the score without a full run`() {
        val store = store()
        val sampled = (record(store, sampled = true) as RecordResult.Stored).entry
        val shown = store.shownScore()!!
        assertEquals(sampled.runId, shown.entry.runId)
        assertEquals(null, shown.sampledNewer)
    }

    @Test
    fun `a full run newer than the sampled run is shown alone`() {
        val store = store()
        record(store, sampled = true)
        val full = (record(store) as RecordResult.Stored).entry
        val shown = store.shownScore()!!
        assertEquals(full.runId, shown.entry.runId)
        assertEquals(null, shown.sampledNewer)
    }

    @Test
    fun `subset and audit runs are never shown or put beside the score`() {
        val store = store()
        val report = report("Killed", "Survived")
        val full = (record(store) as RecordResult.Stored).entry
        store.record(RunRecord(Reconciler.reconcile(emptyList(), report, true), report, false, true, 30, target = "lib", subset = true))
        now = now.plus(Duration.ofMinutes(1))
        store.record(RunRecord(Reconciler.reconcile(emptyList(), report, true), report, false, true, 30, target = "lib", audit = true))
        val shown = store.shownScore()!!
        assertEquals(full.runId, shown.entry.runId)
        assertEquals(null, shown.sampledNewer)
    }

    @Test
    fun `a subset rerun is stored as a subset and never becomes the last score`() {
        val store = store()
        val report = report("Killed", "Survived")
        record(store)
        val subset = store.record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, false, true, null, target = "lib/a.dart", subset = true))
        assertTrue((subset as RecordResult.Stored).entry.subset)
        assertEquals(false, store.lastScore()!!.subset)
        assertEquals(null, store.lastFor("lib/a.dart"))
    }

    @Test
    fun `the run's start time is recorded on the entry`() {
        val report = report("Killed")
        val stored = store().record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, false, true, null, startedAtMillis = 1234L))
        assertEquals(1234L, (stored as RecordResult.Stored).entry.startedAtMillis)
    }

    @Test
    fun `status changes are computed only for keys in both runs`() {
        val store = store()
        record(store, report("Survived", "Killed"))
        record(store, report("Killed", "Survived", "Survived"))
        val (newer, older) = store.load().entries
        assertEquals(mapOf("id:1" to Change.NEWLY_KILLED, "id:2" to Change.NEWLY_SURVIVED), HistoryStore.changes(older, newer))
    }

    @Test
    fun `dropping stableIds does not join old id keys to new composite keys`() {
        val store = store()
        record(store, report("Survived"), stableIds = true)
        record(store, report("Killed"), stableIds = false)
        val (newer, older) = store.load().entries
        assertEquals(emptyMap<String, Change>(), HistoryStore.changes(older, newer))
    }

    @Test
    fun `reportName must contain runId and be a plain file name`() {
        fun errors(name: String): List<*> {
            val config = ConfigJson.read(javaClass.getResource("/configs/spec-example.json")!!.readText()) as ObjectNode
            (config["workspaces"][0]["storage"] as ObjectNode).put("reportName", name)
            return ConfigSchema.validate(config)
        }
        assertEquals(emptyList<Any>(), errors("{workspace}-{runId}.json"))
        assertTrue(errors("run.json").isNotEmpty())
        assertTrue(errors("sub/{runId}.json").isNotEmpty())
    }

    @Test
    fun `a run fingerprint survives a store and load`() {
        val fingerprint = pl.rynasiewicz.mutationtesting.controller.RunFingerprint(mapOf("adapter.id" to "dart_mutant", "timeout" to "30"), "windows")
        val report = report("Killed")
        store().record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, invalid = false, stableIds = true, sampleSize = null, fingerprint = fingerprint))
        assertEquals(fingerprint, store().load().entries.single().fingerprint)
    }

    @Test
    fun `an entry written without a fingerprint loads with none`() {
        Files.createDirectories(root.resolve("app"))
        root.resolve("app").resolve("old.json" + HistoryStore.ENTRY_SUFFIX).writeText("""{"runId":"r1","workspace":"app","report":"old.json"}""")
        assertEquals(null, store().load().entries.single().fingerprint)
    }
}
