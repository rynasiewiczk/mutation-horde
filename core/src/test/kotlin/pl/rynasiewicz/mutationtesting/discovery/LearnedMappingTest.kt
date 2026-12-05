package pl.rynasiewicz.mutationtesting.discovery

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.NamingEntry
import pl.rynasiewicz.mutationtesting.config.SourceFiles
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.config.TestFiles
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.AdapterEvent
import pl.rynasiewicz.mutationtesting.controller.Watch
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.RunRecord
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.RecordResult
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.Reconciler
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import kotlin.io.path.writeText

class LearnedMappingTest {
    @TempDir
    lateinit var dir: Path

    private val root get() = dir.resolve("ws").also(Files::createDirectories)
    private var now = Instant.parse("2026-10-29T10:00:00Z")
    private val watch = listOf("lib/**")

    private fun write(vararg paths: String) = paths.forEach { rel ->
        root.resolve(rel).also { Files.createDirectories(it.parent); it.writeText(rel) }
    }

    private fun store(workspace: String = "app", storage: Storage = Storage(reports = "r", reportName = "{runId}.json")) =
        HistoryStore(dir.resolve("history-$workspace"), workspace, storage) { now }

    /** A mutant on [source] with optional `coveredBy` / `killedBy` test ids. */
    private data class M(val source: String, val coveredBy: List<String>? = null, val killedBy: List<String>? = null)

    /** A report; [tests] maps a test-file key to its test ids, null leaves `testFiles` out. */
    private fun report(
        mutants: List<M>,
        tests: Map<String, List<String>>? = mapOf("test/a_test.dart" to listOf("t1")),
        incomplete: Boolean = false,
    ): MutationReport {
        val tree = ConfigJson.read("""{"schemaVersion": "2", "thresholds": {"high": 80, "low": 60}, "files": {}}""") as ObjectNode
        if (incomplete) tree.put("testFilesIncomplete", true)
        mutants.forEachIndexed { i, m ->
            val file = (tree["files"] as ObjectNode).withObjectProperty(m.source)
            file.put("language", "dart").put("source", "a\nb\nc\n")
            val mutant = file.withArrayProperty("mutants").addObject()
                .put("id", "m$i").put("mutatorName", "M").put("replacement", "x").put("status", if (m.killedBy.isNullOrEmpty()) "Survived" else "Killed")
            mutant.putObject("location").also {
                it.putObject("start").put("line", 1).put("column", 1)
                it.putObject("end").put("line", 1).put("column", 2)
            }
            m.coveredBy?.let { ids -> mutant.putArray("coveredBy").also { a -> ids.forEach(a::add) } }
            m.killedBy?.let { ids -> mutant.putArray("killedBy").also { a -> ids.forEach(a::add) } }
        }
        tests?.let { files ->
            val node = tree.putObject("testFiles")
            files.forEach { (key, ids) -> node.putObject(key).putArray("tests").also { a -> ids.forEach { a.addObject().put("id", it).put("name", it) } } }
        }
        return MutationReport.read(tree)
    }

    private fun record(store: HistoryStore, report: MutationReport, sampled: Boolean = false, testsRestricted: Boolean = false, subset: Boolean = false): RecordResult =
        store.record(RunRecord(
            Reconciler.reconcile(emptyList(), report, sampled), report, invalid = false, stableIds = true, sampleSize = if (sampled) 5 else null,
            watched = Watch.fingerprint(root, watch), testsRestricted = testsRestricted, subset = subset,
        ))
            .also { now = now.plus(Duration.ofMinutes(1)) }

    private fun learn(store: HistoryStore, learn: Boolean = true, reportRoot: String? = null) =
        LearnedMapping(root, reportRoot).learn(store, learn, Watch.fingerprint(root, watch))

    private fun pairs(learning: Learning) = learning.links.map { Triple(it.source, it.test, it.kind) }

    @Test
    fun `coveredBy and killedBy resolve through testFiles to test files`() {
        write("lib/a.dart", "test/a_test.dart", "test/b_test.dart")
        val store = store()
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1", "t2"), killedBy = listOf("t2"))), mapOf("test/a_test.dart" to listOf("t1"), "test/b_test.dart" to listOf("t2"))))
        assertEquals(
            listOf(Triple("lib/a.dart", "test/a_test.dart", LinkKind.COVERED), Triple("lib/a.dart", "test/b_test.dart", LinkKind.KILLED)),
            pairs(learn(store)),
        )
    }

    @Test
    fun `a report merged by the dart_mutant adapter forms links`() {
        write("lib/a.dart", "test/a_test.dart")
        val fixture = Path.of(javaClass.getResource("/merged-report/report.json")!!.toURI())
        val report = MutationReport.read(ConfigJson.read(Files.readString(fixture)))
        val store = store()
        record(store, report)
        assertEquals(listOf(Triple("lib/a.dart", "test/a_test.dart", LinkKind.KILLED)), pairs(learn(store)))
    }

    @Test
    fun `killedBy alone implies covered and killed outranks covered`() {
        write("lib/a.dart", "test/a_test.dart")
        val store = store()
        record(store, report(listOf(M("lib/a.dart", killedBy = listOf("t1")), M("lib/a.dart", coveredBy = listOf("t1")))))
        assertEquals(listOf(Triple("lib/a.dart", "test/a_test.dart", LinkKind.KILLED)), pairs(learn(store)))
        assertEquals("learned:killed", LinkKind.KILLED.provenance)
    }

    @Test
    fun `only runs the history store accepted teach links`() {
        write("lib/a.dart", "test/a_test.dart")
        val store = store()
        val report = report(listOf(M("lib/a.dart", coveredBy = listOf("t1"))))
        val partial = Reconciler.reconcile(listOf(AdapterEvent.MutantStarted("m0")), null, sampled = false)
        store.record(RunRecord(partial, null, invalid = false, stableIds = true, sampleSize = null))
        store.record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, invalid = true, stableIds = true, sampleSize = null))
        store.record(RunRecord(Reconciler.reconcile(emptyList(), report, false), null, invalid = false, stableIds = true, sampleSize = null))
        assertEquals(emptyList<LearnedLink>(), learn(store).links)
    }

    @Test
    fun `learning off learns nothing`() {
        write("lib/a.dart", "test/a_test.dart")
        val store = store()
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1")))))
        assertEquals(emptyList<LearnedLink>(), learn(store, learn = false).links)
    }

    @Test
    fun `test-file keys are rebased with reportRoot and a key escaping the workspace is rejected`() {
        write("pkg/lib/a.dart", "pkg/test/a_test.dart")
        val store = store()
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1", "t9"))), mapOf("test/a_test.dart" to listOf("t1"), "../../x_test.dart" to listOf("t9"))))
        val learning = learn(store, reportRoot = "pkg")
        assertEquals(listOf(Triple("pkg/lib/a.dart", "pkg/test/a_test.dart", LinkKind.COVERED)), pairs(learning))
        assertTrue(learning.problems.any { "../../x_test.dart" in it }, learning.problems.toString())
    }

    @Test
    fun `an absent coveredBy removes nothing, a newer full run lacking a test removes its link`() {
        write("lib/a.dart", "test/a_test.dart", "test/b_test.dart")
        val tests = mapOf("test/a_test.dart" to listOf("t1"), "test/b_test.dart" to listOf("t2"))
        val store = store()
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1", "t2"))), tests))
        record(store, report(listOf(M("lib/a.dart")), tests))
        assertEquals(2, learn(store).links.size)
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1"))), tests))
        assertEquals(listOf(Triple("lib/a.dart", "test/a_test.dart", LinkKind.COVERED)), pairs(learn(store)))
    }

    @Test
    fun `a sampled run only adds links`() {
        write("lib/a.dart", "test/a_test.dart", "test/b_test.dart")
        val tests = mapOf("test/a_test.dart" to listOf("t1"), "test/b_test.dart" to listOf("t2"))
        val store = store()
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1"))), tests))
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t2"))), tests), sampled = true)
        assertEquals(listOf("test/a_test.dart", "test/b_test.dart"), learn(store).links.map { it.test })
    }

    @Test
    fun `an id missing from testFiles is skipped and counted`() {
        write("lib/a.dart", "test/a_test.dart")
        val store = store()
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1", "ghost")))))
        val learning = learn(store)
        assertEquals(1, learning.links.size)
        assertTrue(learning.problems.any { "skipped 1 id" in it }, learning.problems.toString())
    }

    private val f1 = "test/a_test.dart"
    private val f2 = "test/b_test.dart"

    @Test
    fun `an unrestricted run with an incomplete empty testFiles keeps earlier links and reports no problem`() {
        write("lib/a.dart", f1, f2)
        val store = store()
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1"))), mapOf(f1 to listOf("t1"))))
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1"))), emptyMap(), incomplete = true))
        val learning = learn(store)
        assertEquals(listOf(Triple("lib/a.dart", f1, LinkKind.COVERED)), pairs(learning))
        assertEquals(emptyList<String>(), learning.problems)
    }

    @Test
    fun `without the incomplete flag an unresolved id keeps earlier links and is noted exactly`() {
        write("lib/a.dart", f1, f2)
        val store = store()
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1"))), mapOf(f1 to listOf("t1"))))
        val second = record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1"))), emptyMap())) as RecordResult.Stored
        val learning = learn(store)
        assertEquals(listOf(Triple("lib/a.dart", f1, LinkKind.COVERED)), pairs(learning))
        assertEquals(
            listOf("Run ${second.entry.runId}: skipped 1 id(s) in coveredBy or killedBy missing from testFiles"),
            learning.problems,
        )
    }

    @Test
    fun `a partly resolved unrestricted run adds its link and keeps the earlier one`() {
        write("lib/a.dart", f1, f2)
        val store = store()
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t2"))), mapOf(f2 to listOf("t2"))))
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1", "t2x"))), mapOf(f1 to listOf("t1")), incomplete = true))
        assertEquals(
            listOf(Triple("lib/a.dart", f1, LinkKind.COVERED), Triple("lib/a.dart", f2, LinkKind.COVERED)),
            pairs(learn(store)),
        )
    }

    @Test
    fun `a fully resolved unrestricted run replaces the earlier links`() {
        write("lib/a.dart", f1, f2)
        val store = store()
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t2"))), mapOf(f2 to listOf("t2"))))
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1"))), mapOf(f1 to listOf("t1"))))
        assertEquals(listOf(Triple("lib/a.dart", f1, LinkKind.COVERED)), pairs(learn(store)))
    }

    @Test
    fun `an unresolved killer with resolved coverage does not replace earlier links`() {
        write("lib/a.dart", f1, f2)
        val store = store()
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t2"))), mapOf(f2 to listOf("t2"))))
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1"), killedBy = listOf("ghost"))), mapOf(f1 to listOf("t1")), incomplete = true))
        assertEquals(listOf(f1, f2), learn(store).links.map { it.test })
    }

    @Test
    fun `a report without testFiles or without coveredBy learns nothing and keeps earlier links`() {
        write("lib/a.dart", "test/a_test.dart")
        val store = store()
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1")))))
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf())), tests = null))
        record(store, report(listOf(M("lib/a.dart"))))
        assertEquals(listOf(Triple("lib/a.dart", "test/a_test.dart", LinkKind.COVERED)), pairs(learn(store)))
    }

    @Test
    fun `a link whose test or source no longer exists is dropped, so a renamed source starts fresh`() {
        write("lib/a.dart", "test/a_test.dart")
        val store = store()
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1")))))
        Files.move(root.resolve("lib/a.dart"), root.resolve("lib/b.dart"))
        assertEquals(emptyList<LearnedLink>(), learn(store).links)
    }

    @Test
    fun `a link whose source changed since the learning run is stale`() {
        write("lib/a.dart", "test/a_test.dart")
        val store = store()
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1")))))
        assertEquals(listOf(false), learn(store).links.map { it.stale })
        root.resolve("lib/a.dart").writeText("changed")
        assertEquals(listOf(true), learn(store).links.map { it.stale })
    }

    @Test
    fun `links come from the stored history, so they survive a restart and follow pruning`() {
        write("lib/a.dart", "lib/b.dart", "test/a_test.dart")
        val storage = Storage(reports = "r", reportName = "{runId}.json", keepRuns = 2)
        record(store(storage = storage), report(listOf(M("lib/b.dart", coveredBy = listOf("t1")))))
        record(store(storage = storage), report(listOf(M("lib/a.dart", coveredBy = listOf("t1")))))
        assertEquals(listOf("lib/a.dart", "lib/b.dart"), learn(store(storage = storage)).links.map { it.source })
        record(store(storage = storage), report(listOf(M("lib/a.dart", coveredBy = listOf("t1")))))
        assertEquals(listOf("lib/a.dart"), learn(store(storage = storage)).links.map { it.source })
    }

    @Test
    fun `one workspace's reports never add links to another`() {
        write("lib/a.dart", "test/a_test.dart")
        record(store("a"), report(listOf(M("lib/a.dart", coveredBy = listOf("t1")))))
        assertEquals(emptyList<LearnedLink>(), learn(store("b")).links)
    }

    private val workspace = Workspace(
        name = "app",
        root = ".",
        sources = SourceFiles(listOf("lib/**/*.dart")),
        tests = TestFiles(listOf("test/**/*_test.dart"), naming = listOf(NamingEntry(test = "{dir}/{name}_test.{ext}"))),
        adapter = Adapter(run = listOf("adapter")),
    )

    @Test
    fun `learned and naming links merge, a pair found by both shows both provenances and is listed once`() {
        write("lib/a.dart", "test/a_test.dart", "test/other_test.dart")
        val links = listOf(LearnedLink("lib/a.dart", "test/a_test.dart", LinkKind.KILLED, false), LearnedLink("lib/a.dart", "test/other_test.dart", LinkKind.COVERED, true))
        val discovery = RelatedTests(DefaultDiscovery, { _, _ -> links }) { error("no listTargets") }.of(workspace, root)
        val tests = discovery.targets.single().tests
        assertEquals(listOf("learned:killed", "naming:{dir}/{name}_test.{ext}"), tests.first { it.path == "test/a_test.dart" }.provenance)
        val stale = tests.first { it.path == "test/other_test.dart" }
        assertEquals(listOf("learned:covered"), stale.provenance)
        assertTrue(stale.stale)
        assertEquals(listOf("test/a_test.dart", "test/other_test.dart"), discovery.testsFor("lib/a.dart"))
        assertEquals(emptyList<String>(), discovery.unmatchedTests)
    }

    @Test
    fun `learned links merge into listTargets output too`() {
        val listed = Discovery.fromListTargets("""[{"target": "lib/a.dart", "tests": ["test/a_test.dart"]}]""")
        val links = listOf(LearnedLink("lib/a.dart", "test/b_test.dart", LinkKind.COVERED, false))
        val adapter = workspace.copy(adapter = Adapter(run = listOf("adapter"), listTargets = listOf("list")))
        val discovery = RelatedTests(DefaultDiscovery, { _, _ -> links }) { listed }.of(adapter, root)
        assertEquals(
            listOf(RelatedTest("test/a_test.dart", listOf(Discovery.LIST_TARGETS)), RelatedTest("test/b_test.dart", listOf("learned:covered"))),
            discovery.targets.single().tests,
        )
    }

    @Test
    fun `a learned test outside tests include or inside tests exclude is not related`() {
        write("lib/a.dart", "test/a_test.dart", "test/gone_test.dart", "tool/a_check.dart")
        val links = listOf("test/a_test.dart", "test/gone_test.dart", "tool/a_check.dart").map { LearnedLink("lib/a.dart", it, LinkKind.COVERED, false) }
        val excluding = workspace.copy(tests = workspace.tests!!.copy(exclude = listOf("test/gone_test.dart")))
        val discovery = RelatedTests(DefaultDiscovery, { _, _ -> links }) { error("no listTargets") }.of(excluding, root)
        assertEquals(listOf("test/a_test.dart"), discovery.testsFor("lib/a.dart"))
    }

    @Test
    fun `only an unrestricted run removes links, restricted and subset runs only add`() {
        write("lib/a.dart", "test/a_test.dart", "test/b_test.dart")
        val tests = mapOf("test/a_test.dart" to listOf("t1"), "test/b_test.dart" to listOf("t2"))
        val store = store()
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1", "t2"))), tests))
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1"))), tests), testsRestricted = true)
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1"))), tests), subset = true)
        assertEquals(listOf("test/a_test.dart", "test/b_test.dart"), learn(store).links.map { it.test })
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1"))), tests))
        assertEquals(listOf("test/a_test.dart"), learn(store).links.map { it.test })
    }

    /** An adapter-files change (CONFIG_CHANGED) leaves link removal to the next unrestricted run. */
    @Test
    fun `after an adapter change a restricted run removes no link and the next unrestricted run does`() {
        write("lib/a.dart", "test/a_test.dart", "test/b_test.dart")
        val tests = mapOf("test/a_test.dart" to listOf("t1"), "test/b_test.dart" to listOf("t2"))
        val store = store()
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1", "t2"))), tests))
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1"))), tests), testsRestricted = true)
        assertEquals(listOf("test/a_test.dart", "test/b_test.dart"), learn(store).links.map { it.test })
        record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1"))), tests))
        assertEquals(listOf("test/a_test.dart"), learn(store).links.map { it.test })
    }

    @Test
    fun `history records whether tests were restricted and whether the run was a subset`() {
        write("lib/a.dart", "test/a_test.dart")
        val store = store()
        val stored = record(store, report(listOf(M("lib/a.dart", coveredBy = listOf("t1")))), testsRestricted = true, subset = true) as RecordResult.Stored
        val loaded = store.load().entries.single()
        assertTrue(stored.entry.testsRestricted && stored.entry.subset)
        assertTrue(loaded.testsRestricted && loaded.subset)
    }

    @Test
    fun `an old entry without the flags reads as unrestricted`() {
        val entry = ConfigJson.mapper.readValue("""{"runId":"r","report":"x"}""", HistoryEntry::class.java)
        assertEquals(false, entry.testsRestricted)
        assertEquals(false, entry.subset)
    }

    @Test
    fun `a learned link attaches to the deepest enclosing target`() {
        val discovery = Discovery(
            listOf(DiscoveredTarget("lib/a", emptyList()), DiscoveredTarget("lib/a/b", emptyList())),
            emptyList(),
        ).withLearned(
            listOf(
                LearnedLink("lib/a/foo.dart", "test/foo_test.dart", LinkKind.COVERED, false),
                LearnedLink("lib/a/b/bar.dart", "test/bar_test.dart", LinkKind.KILLED, false),
            ),
        )
        assertEquals(listOf("test/foo_test.dart"), discovery.targets.first { it.path == "lib/a" }.tests.map { it.path })
        assertEquals(listOf("test/bar_test.dart"), discovery.targets.first { it.path == "lib/a/b" }.tests.map { it.path })
    }

    @Test
    fun `links taught by a discarded history entry are dropped, those of migrated entries are kept`() {
        write("lib/a.dart", "lib/b.dart", "test/a_test.dart")
        val store = store()
        val discarded = (record(store, report(listOf(M("lib/a.dart", killedBy = listOf("t1"))))) as RecordResult.Stored).entry
        record(store, report(listOf(M("lib/b.dart", killedBy = listOf("t1")))))
        val file = dir.resolve("history-app").resolve(discarded.report + HistoryStore.ENTRY_SUFFIX)
        val tree = ConfigJson.mapper.readTree(file.toFile()) as ObjectNode
        tree.put("stableIds", false).put("keyVersion", "")
        Files.writeString(file, ConfigJson.mapper.writeValueAsString(tree))
        Files.delete(dir.resolve("history-app").resolve(discarded.report))
        assertEquals(listOf(Triple("lib/b.dart", "test/a_test.dart", LinkKind.KILLED)), pairs(learn(store)))
    }
}
