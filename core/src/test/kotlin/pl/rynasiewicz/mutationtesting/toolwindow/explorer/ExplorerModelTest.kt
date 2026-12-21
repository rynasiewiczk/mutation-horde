package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.MutationConfig
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.RunFingerprint
import pl.rynasiewicz.mutationtesting.controller.StaleReason
import pl.rynasiewicz.mutationtesting.controller.Staleness
import pl.rynasiewicz.mutationtesting.controller.UsedTest
import pl.rynasiewicz.mutationtesting.discovery.DiscoveredTarget
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.RelatedTest
import pl.rynasiewicz.mutationtesting.history.Attempt
import pl.rynasiewicz.mutationtesting.history.RunRecord
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.ReusedFile
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.decoration.FolderScores
import pl.rynasiewicz.mutationtesting.report.Reconciler
import pl.rynasiewicz.mutationtesting.report.ScoreLevel
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

class ExplorerModelTest {
    @TempDir
    lateinit var root: Path

    private val thresholds = Thresholds(high = 80, low = 60)
    private val watched = mapOf("lib/a.dart" to "h1")

    /** A report holding [files], each a file key to its mutant statuses. */
    private fun report(vararg files: Pair<String, List<String>>): MutationReport {
        val tree = ProtocolFixtures.report("2")
        val template = tree["files"][ProtocolFixtures.FILE] as ObjectNode
        val out = (tree["files"] as ObjectNode).also { it.removeAll() }
        var id = 0
        files.forEach { (key, statuses) ->
            val file = template.deepCopy()
            val mutants = file.putArray("mutants") as ArrayNode
            statuses.forEach { mutants.add(ProtocolFixtures.mutant("${++id}", 1, it)) }
            out.set<ObjectNode>(key, file)
        }
        return MutationReport.read(tree)
    }

    private class FakeHistory(val runs: List<Pair<HistoryEntry, MutationReport>>, override val skipped: List<pl.rynasiewicz.mutationtesting.history.SkippedRow> = emptyList()) : RunHistory {
        override val entries get() = runs.map { it.first }.sortedByDescending { it.runId }
        override fun report(entry: HistoryEntry) = runs.first { it.first == entry }.second
    }

    private fun entry(runId: String, target: String?, sampled: Boolean = false, watched: Map<String, String> = this.watched, subset: Boolean = false, tests: Map<String, UsedTest> = emptyMap()) =
        HistoryEntry(runId = runId, target = target, sampled = sampled, sampleSize = if (sampled) 20 else null, watched = watched, subset = subset, fingerprint = RunFingerprint(), tests = tests, manifests = emptyMap())

    /** [paths] as a run records the tests discovery selected, each with the hash [unchangedTests] reports. */
    private fun ran(vararg paths: String) = paths.associateWith { UsedTest(TEST_HASH, listOf("naming:dart")) }

    private val unchangedTests: (Set<String>) -> Map<String, String> = { it.associateWith { TEST_HASH } }

    private fun discovery(vararg targets: DiscoveredTarget, allTests: List<String> = listOf("test/a_test.dart", "test/b_test.dart", "test/c_test.dart")) =
        Discovery(targets.toList(), emptyList(), allTests)

    private fun view(
        name: String = "app",
        discovery: Discovery = discovery(DiscoveredTarget("lib/a.dart", emptyList())),
        runs: List<Pair<HistoryEntry, MutationReport>> = emptyList(),
        fingerprint: Map<String, String> = watched,
        running: Boolean = false,
        sourceHashes: (Set<String>) -> Map<String, String> = { emptyMap() },
        attempts: Map<String, Attempt> = emptyMap(),
        runFingerprint: Map<String, String> = emptyMap(),
        skipped: List<pl.rynasiewicz.mutationtesting.history.SkippedRow> = emptyList(),
    ) = WorkspaceView(name, discovery, FakeHistory(runs, skipped), fingerprint, running, thresholds, reportRoot = null, sourceHashes = sourceHashes, attempts = attempts, runFingerprint = runFingerprint)

    private val withTest = discovery(DiscoveredTarget("lib/a.dart", listOf(RelatedTest("test/a_test.dart", listOf("naming:dart")))))

    private fun target(view: WorkspaceView, path: String = "lib/a.dart") =
        ExplorerModel.roots(listOf(view)).single().targets.single { it.path == path }

    @Test
    fun `one root per workspace, its targets sorted`() {
        val roots = ExplorerModel.roots(
            listOf(
                view("app", discovery(DiscoveredTarget("lib/b.dart", emptyList()), DiscoveredTarget("lib/a.dart", emptyList()))),
                view("plugin", discovery(DiscoveredTarget("src/x.kt", emptyList()))),
            ),
        )
        assertEquals(listOf("app", "plugin"), roots.map { it.workspace })
        assertEquals(listOf("lib/a.dart", "lib/b.dart"), roots[0].targets.map { it.path })
    }

    @Test
    fun `a workspace root carries its discovery problems`() {
        val problem = "listTargets output was rejected: /: must be an array"
        val discovery = discovery(DiscoveredTarget("lib/a.dart", emptyList())).copy(problems = listOf(problem))
        assertEquals(listOf(problem), ExplorerModel.roots(listOf(view(discovery = discovery))).single().problems)
    }

    @Test
    fun `an unscored run shows why instead of the no-score dash`() {
        val attempt = Attempt("lib/a.dart", 5, "no score: 0 mutants, adapter failed, no report")
        assertEquals(ScoreLabel(attempt.summary, null), target(view(attempts = mapOf("lib/a.dart" to attempt))).score)
    }

    @Test
    fun `a newer scored run hides an older unscored one`() {
        val run = HistoryEntry(runId = "1", target = "lib/a.dart", finishedAtMillis = 10, watched = watched)
        val attempt = Attempt("lib/a.dart", 5, "no score: 0 mutants, adapter failed, no report")
        val t = target(view(runs = listOf(run to report("lib/a.dart" to listOf("Killed"))), attempts = mapOf("lib/a.dart" to attempt)))
        assertEquals("100.00%", t.score.text)
    }

    @Test
    fun `an unscored folder run labels the folder`() {
        val attempt = Attempt("lib/nav", 5, "no score: 0 mutants, adapter failed, no report")
        val v = view(discovery = discovery(DiscoveredTarget("lib/nav/x.dart", emptyList())), attempts = mapOf("lib/nav" to attempt))
        val lib = ExplorerModel.roots(listOf(v)).single().nodes.single() as ExplorerFolder
        assertEquals(attempt.summary, lib.children.filterIsInstance<ExplorerFolder>().single().score.text)
    }

    @Test
    fun `a file whose results were carried over shows where they were verified and notes it on the score`() {
        val reused = ReusedFile("r0", 2, 1_700_000_000_000L)
        val run = HistoryEntry(runId = "2", target = "lib/a.dart", watched = watched, reused = mapOf("lib/a.dart" to reused))
        val t = target(view(runs = listOf(run to report("lib/a.dart" to listOf("Killed")))))
        assertEquals(ReuseText.fileNote(reused), t.reuseNote)
        assertEquals("100.00%", t.score.text)
        assertTrue(t.score.tooltip!!.endsWith(ReuseText.scoreNote(listOf(reused), 1)!!), t.score.tooltip)
    }

    @Test
    fun `a file scored from a covering folder run keeps its own reuse note but not the run-wide count`() {
        val reused = ReusedFile("r0", 2, 1_700_000_000_000L)
        val both = discovery(DiscoveredTarget("lib/a.dart", emptyList()), DiscoveredTarget("lib/b.dart", emptyList()))
        val run = HistoryEntry(runId = "2", target = "lib", watched = watched, reused = mapOf("lib/a.dart" to reused))
        val t = target(view(discovery = both, runs = listOf(run to report("lib/a.dart" to listOf("Killed"), "lib/b.dart" to listOf("Killed")))))
        assertEquals(ReuseText.fileNote(reused), t.reuseNote)
        assertFalse(t.score.tooltip.orEmpty().contains("files reused"), t.score.tooltip)
    }

    @Test
    fun `a file tested afresh has no reuse note`() {
        val run = HistoryEntry(runId = "1", target = "lib/a.dart", watched = watched)
        val t = target(view(runs = listOf(run to report("lib/a.dart" to listOf("Killed")))))
        assertNull(t.reuseNote)
        assertFalse(t.score.tooltip.orEmpty().contains("reused"))
    }

    @Test
    fun `a stored run with no mutants says so`() {
        val run = HistoryEntry(runId = "1", target = "lib/a.dart", watched = watched)
        assertEquals(ExplorerModel.NO_MUTANTS, target(view(runs = listOf(run to report("lib/a.dart" to emptyList())))).score.text)
    }

    @Test
    fun `no run is NO_RUN with no score`() {
        val t = target(view())
        assertEquals(StaleReason.NO_RUN, t.staleness.reason)
        assertEquals(ScoreLabel(EMPTY, null), t.score)
    }

    @Test
    fun `with no watch globs a STALE dot follows an edited reported source, as the highlight does`() {
        val run = entry("1", "lib/a.dart", watched = emptyMap()).copy(sources = mapOf("lib/a.dart" to "h1"))
        val runs = listOf(run to report("lib/a.dart" to listOf("Survived")))
        assertEquals(StaleReason.FRESH, target(view(runs = runs, fingerprint = emptyMap(), sourceHashes = { mapOf("lib/a.dart" to "h1") })).staleness.reason)
        assertEquals(StaleReason.SOURCE_CHANGED, target(view(runs = runs, fingerprint = emptyMap(), sourceHashes = { mapOf("lib/a.dart" to "h2") })).staleness.reason)
    }

    @Test
    fun `a changed watched file makes the target stale, and a newer sampled run never clears it`() {
        val full = entry("1", "lib/a.dart", watched = mapOf("lib/a.dart" to "old"))
        val sampled = entry("2", "lib/a.dart", sampled = true)
        val t = target(view(runs = listOf(full to report("lib/a.dart" to listOf("Killed")), sampled to report("lib/a.dart" to listOf("Killed")))))
        assertEquals(StaleReason.SOURCE_CHANGED, t.staleness.reason)
    }

    @Test
    fun `a deleted source drops out of the tree, run history or not`() {
        val run = entry("1", "lib/a.dart") to report("lib/a.dart" to listOf("Killed"))
        val roots = ExplorerModel.roots(listOf(view(discovery = discovery(DiscoveredTarget("lib/b.dart", emptyList())), runs = listOf(run))))
        assertEquals(listOf("lib/b.dart"), roots.single().targets.map { it.path })
    }

    @Test
    fun `a renamed source is NO_RUN under its new name, even below a folder run`() {
        val own = entry("1", "lib/a.dart") to report("lib/a.dart" to listOf("Killed"))
        val folder = entry("2", "lib") to report("lib/a.dart" to listOf("Killed"))
        val renamed = discovery(DiscoveredTarget("lib/renamed.dart", emptyList()))
        listOf(own, folder).forEach { assertEquals(StaleReason.NO_RUN, target(view(discovery = renamed, runs = listOf(it)), "lib/renamed.dart").staleness.reason) }
    }

    @Test
    fun `a deleted reported source is never read as unchanged`() {
        val run = entry("1", "lib/a.dart", watched = emptyMap()).copy(sources = mapOf("lib/a.dart" to "h1"))
        val t = target(view(runs = listOf(run to report("lib/a.dart" to listOf("Killed"))), fingerprint = emptyMap(), sourceHashes = { emptyMap() }))
        assertEquals(StaleReason.SOURCE_CHANGED, t.staleness.reason)
        assertEquals(listOf("lib/a.dart"), t.staleness.changedPaths)
    }

    @Test
    fun `a deleted related test is TESTS_CHANGED`() {
        val run = entry("1", "lib/a.dart").copy(tests = mapOf("test/a_test.dart" to UsedTest("h", listOf("import"))))
        val t = target(view(runs = listOf(run to report("lib/a.dart" to listOf("Killed"))), sourceHashes = { emptyMap() }))
        assertEquals(Staleness(StaleReason.TESTS_CHANGED, listOf("test/a_test.dart")), t.staleness)
    }

    @Test
    fun `a dismissed TESTS_CHANGED is FRESH until the tests change again`() {
        val run = entry("1", "lib/a.dart").copy(tests = mapOf("test/a_test.dart" to UsedTest("h", listOf("import"))))
        val runs = listOf(run to report("lib/a.dart" to listOf("Killed")))
        fun at(hash: String, dismissed: Set<String> = emptySet()) =
            target(view(runs = runs, sourceHashes = { p -> p.associateWith { hash } }).copy(dismissed = dismissed))
        val key = at("v2").dismissKey!!
        val dismissed = at("v2", setOf(key))
        assertEquals(Staleness.FRESH, dismissed.staleness)
        assertNull(dismissed.dismissKey)
        val changedAgain = at("v3", setOf(key))
        assertEquals(StaleReason.TESTS_CHANGED, changedAgain.staleness.reason)
        assertNotEquals(key, changedAgain.dismissKey)
    }

    @Test
    fun `a dismissed target is presented as dismissed with an approximate score`() {
        val run = entry("1", "lib/a.dart").copy(tests = mapOf("test/a_test.dart" to UsedTest("h", listOf("import"))))
        val runs = listOf(run to report("lib/a.dart" to listOf("Killed")))
        fun at(hash: String, dismissed: Set<String> = emptySet()) =
            target(view(discovery = withTest, runs = runs, sourceHashes = { p -> p.associateWith { hash } }).copy(dismissed = dismissed))
        val key = at("v2").dismissKey!!
        val t = at("v2", setOf(key))
        assertTrue(t.dismissed)
        assertEquals(RowStatus.DISMISSED, ExplorerBadges.status(t))
        assertEquals("Changes dismissed", ExplorerBadges.badge(t))
        assertEquals("~100.00%", ScoreText.display(ExplorerBadges.status(t), t.score))
    }

    @Test
    fun `a dismissed target whose tests are edited again shows tests changed`() {
        val run = entry("1", "lib/a.dart").copy(tests = mapOf("test/a_test.dart" to UsedTest("h", listOf("import"))))
        val runs = listOf(run to report("lib/a.dart" to listOf("Killed")))
        val key = target(view(discovery = withTest, runs = runs, sourceHashes = { p -> p.associateWith { "v2" } })).dismissKey!!
        val t = target(view(discovery = withTest, runs = runs, sourceHashes = { p -> p.associateWith { "v3" } }).copy(dismissed = setOf(key)))
        assertFalse(t.dismissed)
        assertEquals(RowStatus.TESTS_CHANGED, ExplorerBadges.status(t))
        assertEquals("Outdated: tests changed", ExplorerBadges.badge(t))
    }

    @Test
    fun `a dismissed target whose source changes shows source changed`() {
        val run = entry("1", "lib/a.dart", watched = mapOf("lib/a.dart" to "old")).copy(tests = mapOf("test/a_test.dart" to UsedTest("h", listOf("import"))))
        val runs = listOf(run to report("lib/a.dart" to listOf("Killed")))
        val key = target(view(discovery = withTest, runs = runs, fingerprint = mapOf("lib/a.dart" to "old"), sourceHashes = { p -> p.associateWith { "v2" } })).dismissKey!!
        val t = target(view(discovery = withTest, runs = runs, sourceHashes = { p -> p.associateWith { "v2" } }).copy(dismissed = setOf(key)))
        assertFalse(t.dismissed)
        assertEquals("Outdated: source changed", ExplorerBadges.badge(t))
    }

    @Test
    fun `a dismissed target whose settings change shows settings changed`() {
        val run = entry("1", "lib/a.dart").copy(tests = mapOf("test/a_test.dart" to UsedTest("h", listOf("import"))), fingerprint = RunFingerprint(mapOf("k" to "1")))
        val runs = listOf(run to report("lib/a.dart" to listOf("Killed")))
        val key = target(view(discovery = withTest, runs = runs, runFingerprint = mapOf("k" to "1"), sourceHashes = { p -> p.associateWith { "v2" } })).dismissKey!!
        val t = target(view(discovery = withTest, runs = runs, runFingerprint = mapOf("k" to "2"), sourceHashes = { p -> p.associateWith { "v2" } }).copy(dismissed = setOf(key)))
        assertFalse(t.dismissed)
        assertEquals("Outdated: settings changed", ExplorerBadges.badge(t))
    }

    @Test
    fun `a settings changed badge can be dismissed and returns when the settings change again`() {
        val run = entry("1", "lib/a.dart").copy(tests = mapOf("test/a_test.dart" to UsedTest("h", listOf("import"))), fingerprint = RunFingerprint(mapOf("k" to "1")))
        val runs = listOf(run to report("lib/a.dart" to listOf("Killed")))
        fun at(now: String, dismissed: Set<String> = emptySet()) =
            target(view(discovery = withTest, runs = runs, runFingerprint = mapOf("k" to now), sourceHashes = { p -> p.associateWith { "v2" } }).copy(dismissed = dismissed))
        val shown = at("2")
        assertEquals("Outdated: settings changed", ExplorerBadges.badge(shown))
        val dismissed = at("2", setOf(shown.dismissKey!!))
        assertTrue(dismissed.dismissed)
        assertEquals("Changes dismissed", ExplorerBadges.badge(dismissed))
        val again = at("3", setOf(shown.dismissKey!!))
        assertFalse(again.dismissed)
        assertEquals("Outdated: settings changed", ExplorerBadges.badge(again))
    }

    @Test
    fun `a folder run rolls up per file scope`() {
        val t = { n: String -> DiscoveredTarget("lib/$n.dart", listOf(RelatedTest("test/${n}_test.dart", listOf("naming:dart")))) }
        val run = entry("1", "lib", watched = mapOf("lib/a.dart" to "old", "lib/b.dart" to "h2"), tests = ran("test/a_test.dart", "test/b_test.dart"))
        val v = view(
            sourceHashes = unchangedTests,
            discovery = discovery(t("a"), t("b")),
            runs = listOf(run to report("lib/a.dart" to listOf("Killed"), "lib/b.dart" to listOf("Killed"))),
            fingerprint = mapOf("lib/a.dart" to "h1", "lib/b.dart" to "h2"),
        )
        val lib = ExplorerModel.roots(listOf(v)).single().nodes.single() as ExplorerFolder
        assertEquals("1 outdated", ExplorerBadges.rollUp(lib))
    }

    @Test
    fun `only a TESTS_CHANGED target has a dismiss key`() {
        val full = entry("1", "lib/a.dart", watched = mapOf("lib/a.dart" to "old"))
        assertNull(target(view(runs = listOf(full to report("lib/a.dart" to listOf("Killed"))))).dismissKey)
    }

    @Test
    fun `a stale target stays FRESH while it runs`() {
        val full = entry("1", "lib/a.dart", watched = mapOf("lib/a.dart" to "old"))
        assertEquals(StaleReason.FRESH, target(view(runs = listOf(full to report("lib/a.dart" to listOf("Killed"))), running = true)).staleness.reason)
    }

    @Test
    fun `a sampled run newer than a full run leaves the full score shown with the sampled estimate beside it`() {
        val full = entry("1", "lib/a.dart")
        val sampled = entry("2", "lib/a.dart", sampled = true)
        val t = target(view(runs = listOf(full to report("lib/a.dart" to listOf("Killed", "Killed", "Killed", "Survived")), sampled to report("lib/a.dart" to listOf("Killed", "Survived")))))
        assertEquals("75.00% · " + ScoreText.sampledNote("50.00%", 2), t.score.text)
    }

    private val two = report("lib/a.dart" to listOf("Killed", "Survived"))

    @Test
    fun `a narrowed run alone gives no score`() {
        val narrowed = entry("1", "lib/a.dart").copy(narrowed = true)
        assertEquals(ExplorerModel.NO_SCORE, target(view(runs = listOf(narrowed to two))).score.text)
    }

    @Test
    fun `a narrowed run newer than a sampled run leaves the survivor list on the sampled run and gives no score`() {
        val sampled = entry("1", "lib/a.dart", sampled = true)
        val narrowed = entry("2", "lib/a.dart").copy(narrowed = true)
        val runs = listOf(sampled to report("lib/a.dart" to listOf("Killed", "Survived")), narrowed to report("lib/a.dart" to listOf("Killed", "Killed")))
        val v = view(runs = runs)
        assertEquals(ScoreLabel(EMPTY, null), target(v).score)
        assertEquals(sampled, ExplorerSurvivors.rows(v.history, "lib/a.dart", null).entry)
    }

    @Test
    fun `a full run, a newer sampled run and a newest narrowed run score the full run with the sampled note`() {
        val full = entry("1", "lib/a.dart")
        val sampled = entry("2", "lib/a.dart", sampled = true)
        val narrowed = entry("3", "lib/a.dart").copy(narrowed = true)
        val runs = listOf(
            full to report("lib/a.dart" to listOf("Killed", "Killed", "Killed", "Survived")),
            sampled to two,
            narrowed to report("lib/a.dart" to listOf("Survived")),
        )
        assertEquals("75.00% · " + ScoreText.sampledNote("50.00%", 2), target(view(runs = runs)).score.text)
    }

    @Test
    fun `the sampled note counts only the mutants under the path`() {
        val full = entry("1", "lib")
        val sampled = entry("2", "lib/a.dart", sampled = true).copy(sampleSize = 50)
        val runs = listOf(
            full to report("lib/a.dart" to listOf("Killed", "Killed", "Killed", "Survived")),
            sampled to report("lib/a.dart" to listOf("Killed", "Survived"), "lib/b.dart" to listOf("Killed")),
        )
        val t = target(view(discovery = discovery(DiscoveredTarget("lib/a.dart", emptyList())), runs = runs))
        assertTrue(t.score.text.endsWith("(2 mutants)"), t.score.text)
    }

    @Test
    fun `a sampled run alone gives no score`() {
        val sampled = entry("1", "lib/a.dart", sampled = true)
        val t = target(view(runs = listOf(sampled to report("lib/a.dart" to listOf("Killed", "Survived")))))
        assertEquals(ScoreLabel(EMPTY, null), t.score)
    }

    @Test
    fun `an empty denominator shows a dash, never 0 percent, with no colour`() {
        val t = target(view(runs = listOf(entry("1", "lib/a.dart") to report("lib/a.dart" to listOf("CompileError")))))
        assertEquals(ScoreLabel(EMPTY, null), t.score)
    }

    @Test
    fun `the covered score shows only when there is NoCoverage`() {
        val without = target(view(runs = listOf(entry("1", "lib/a.dart") to report("lib/a.dart" to listOf("Killed", "Survived")))))
        assertEquals("50.00%", without.score.text)
        val with = target(view(runs = listOf(entry("1", "lib/a.dart") to report("lib/a.dart" to listOf("Killed", "Survived", "NoCoverage", "NoCoverage")))))
        assertEquals("25.00%, covered 50.00%", with.score.text)
    }

    @Test
    fun `a score equal to high takes the high colour`() {
        val statuses = List(4) { "Killed" } + "Survived"
        val t = target(view(runs = listOf(entry("1", "lib/a.dart") to report("lib/a.dart" to statuses))))
        assertEquals(ScoreLevel.HIGH, t.score.level)
    }

    @Test
    fun `a child with no run of its own shows its slice of the enclosing folder run`() {
        val folder = entry("1", "lib", watched = mapOf("lib/a.dart" to "old"))
        val view = view(
            discovery = discovery(DiscoveredTarget("lib/a.dart", emptyList()), DiscoveredTarget("lib/b.dart", emptyList())),
            runs = listOf(folder to report("lib/a.dart" to listOf("Killed", "Survived"), "lib/b.dart" to listOf("Killed"))),
        )
        val a = target(view, "lib/a.dart")
        assertEquals("50.00%", a.score.text)
        assertEquals(StaleReason.SOURCE_CHANGED, a.staleness.reason)
        assertEquals("100.00%", target(view, "lib/b.dart").score.text)
    }

    @Test
    fun `a score taken from an enclosing folder run names that run's target, an own run names none`() {
        val folder = entry("1", "lib")
        val inherited = target(view(runs = listOf(folder to report("lib/a.dart" to listOf("Survived")))))
        assertEquals("lib", inherited.score.source)
        val own = target(view(runs = listOf(entry("1", "lib/a.dart") to report("lib/a.dart" to listOf("Killed")))))
        assertNull(own.score.source)
    }

    @Test
    fun `a newer folder run covering the child wins over the child's older own run`() {
        val own = entry("1", "lib/a.dart")
        val folder = entry("2", "lib")
        val t = target(view(runs = listOf(own to report("lib/a.dart" to listOf("Killed")), folder to report("lib/a.dart" to listOf("Survived")))))
        assertEquals("0.00%", t.score.text)
    }

    @Test
    fun `a child's own run wins over an older folder run`() {
        val folder = entry("1", "lib")
        val own = entry("2", "lib/a.dart")
        val t = target(view(runs = listOf(own to report("lib/a.dart" to listOf("Killed")), folder to report("lib/a.dart" to listOf("Survived")))))
        assertEquals("100.00%", t.score.text)
    }

    @Test
    fun `related tests show every provenance, and a stale-only target cannot run`() {
        val tests = listOf(
            RelatedTest("test/a_test.dart", listOf("always", "learned:killed", "naming:dart")),
        )
        val related = target(view(discovery = discovery(DiscoveredTarget("lib/a.dart", tests))))
        assertEquals(listOf("test/a_test.dart (always, learned:killed, naming:dart)"), related.tests.map { it.label })
        assertNull(related.testsNote)

        val staleOnly = target(view(discovery = discovery(DiscoveredTarget("lib/a.dart", listOf(RelatedTest("test/a_test.dart", listOf("learned:covered"), stale = true))))))
        assertEquals(FALLBACK, staleOnly.testsNote)
    }

    private val ticked = discovery(
        DiscoveredTarget("lib/a.dart", listOf(RelatedTest("test/a_test.dart", listOf("naming:dart")), RelatedTest("test/b_test.dart", listOf("naming:dart")))),
    )

    private fun request(settings: pl.rynasiewicz.mutationtesting.runconfig.RunSettings): RunRequest {
        val config = MutationConfig(workspaces = listOf(Workspace(name = "app", root = ".")))
        return RunRequest.of(settings, config, root, { ticked.select(it) }) { null }
    }

    @Test
    fun `unticking a test drops it from tests and keeps the run restricted`() {
        val settings = ExplorerRunSettings.settings("app", "lib/a.dart", ticked, unticked = setOf("test/b_test.dart"))
        val request = request(settings!!)
        assertEquals("test/a_test.dart", request.tests)
        assertTrue(request.testsRestricted)
    }

    @Test
    fun `run survivors keeps Run's target and ticked tests and resolves to an unsampled subset`() {
        val base = ExplorerRunSettings.settings("app", "lib/a.dart", ticked, unticked = setOf("test/b_test.dart"))
        val rows = listOf(SurvivorRow("lib/a.dart", "lib/a.dart", "5", 1, 1, "M", "a", "b", noCoverage = false, reason = null))
        val capabilities = setOf(
            pl.rynasiewicz.mutationtesting.config.Capability.MUTANT_TARGET,
            pl.rynasiewicz.mutationtesting.config.Capability.STABLE_IDS,
        )
        val plan = SurvivorRun.plan(SurvivorList(null, "run r1", null, rows), null, stale = false, pl.rynasiewicz.mutationtesting.console.RerunCapabilities(capabilities, idsInArgv = true), base)
        val request = request(plan.settings!!)
        assertEquals("lib/a.dart", request.target)
        assertEquals("test/a_test.dart", request.tests)
        assertTrue(request.subset)
        assertNull(request.sampleSize)
        assertEquals("5", request.variables["mutants"])
    }

    @Test
    fun `unticking every test, or a target without related tests, cannot run`() {
        assertNull(ExplorerRunSettings.settings("app", "lib/a.dart", ticked, unticked = setOf("test/a_test.dart", "test/b_test.dart")))
        assertNull(ExplorerRunSettings.settings("app", "lib/none.dart", ticked, unticked = emptySet()))
    }

    @Test
    fun `nothing unticked leaves the selection to discovery`() {
        val request = request(ExplorerRunSettings.settings("app", "lib/a.dart", ticked, unticked = emptySet())!!)
        assertEquals("test/a_test.dart;test/b_test.dart", request.tests)
        assertTrue(request.testsRestricted)
    }

    @Test
    fun `copy as prompt renders the configured template`() {
        val storage = Storage(reports = "runs", reportName = "{workspace}-{runId}.json")
        var now = Instant.parse("2026-10-31T10:00:00Z")
        val history = HistoryStore(root.resolve("runs"), "app", storage) { now.also { now = it.plus(Duration.ofMinutes(1)) } }
        val r = report("lib/a.dart" to listOf("Killed", "Survived"))
        history.record(RunRecord(Reconciler.reconcile(emptyList(), r, false), r, invalid = false, stableIds = true, sampleSize = null, target = "lib/a.dart"))
        val workspace = Workspace(name = "app", prompts = mapOf("kill" to "Kill in {target} using\n{tests}\nlast: {lastRun}"))
        val text = ExplorerPrompt.text(workspace, "lib/a.dart", listOf("test/a_test.dart"), history, root)
        assertTrue(text.startsWith("Kill in lib/a.dart using\n- test/a_test.dart\nlast: "), text)
        assertTrue(text.endsWith("50.00%"), text)
    }

    @Test
    fun `copy as prompt without a template is an error`() {
        val history = HistoryStore(root.resolve("runs"), "app", Storage(reports = "runs", reportName = "{runId}.json"))
        assertThrows<PromptTemplateMissing> { ExplorerPrompt.text(Workspace(name = "app"), "lib/a.dart", emptyList(), history, root) }
    }

    private companion object {
        const val EMPTY = "–"
        const val FALLBACK = "no related tests, cannot run"
        const val TEST_HASH = "t"
    }

    private fun nodes(view: WorkspaceView) = ExplorerModel.roots(listOf(view)).single().nodes

    private fun outline(nodes: List<ExplorerNode>, depth: Int = 0): List<String> = nodes.flatMap { node ->
        listOf("  ".repeat(depth) + node.name) + ((node as? ExplorerFolder)?.let { outline(it.children, depth + 1) } ?: emptyList())
    }

    private val nested = discovery(
        DiscoveredTarget("lib/b.dart", listOf(RelatedTest("test/b_test.dart", listOf("naming:dart")))),
        DiscoveredTarget("lib/a/y.dart", listOf(RelatedTest("test/y_test.dart", listOf("naming:dart")))),
        DiscoveredTarget("lib/a/x.dart", listOf(RelatedTest("test/x_test.dart", listOf("naming:dart")))),
    )

    @Test
    fun `targets nest under folder nodes, folders before files, each level sorted`() {
        assertEquals(listOf("lib", "  a", "    x.dart", "    y.dart", "  b.dart"), outline(nodes(view(discovery = nested))))
        val lib = nodes(view(discovery = nested)).single() as ExplorerFolder
        assertEquals("lib", lib.path)
        assertEquals("lib/a", (lib.children.first() as ExplorerFolder).path)
        assertEquals("lib/a/x.dart", ((lib.children.first() as ExplorerFolder).children.first() as ExplorerTarget).path)
    }

    @Test
    fun `a folder node sums its files' counts from the shared resolver, as the Project view does`() {
        val folder = entry("1", "lib/a")
        val runs = listOf(folder to report("lib/a/x.dart" to listOf("Killed"), "lib/a/y.dart" to List(9) { "Survived" }))
        val a = (nodes(view(discovery = nested, runs = runs)).single() as ExplorerFolder).children.first() as ExplorerFolder
        assertEquals("10.00%", a.score.text)
        assertEquals(FolderScores.label("lib/a", FakeHistory(runs), null, thresholds), a.score)
        val lib = nodes(view(discovery = nested, runs = runs)).single() as ExplorerFolder
        assertEquals(EMPTY, (nodes(view(discovery = nested)).single() as ExplorerFolder).score.text)
        assertEquals(null, (nodes(view(discovery = nested)).single() as ExplorerFolder).score.level)
        assertEquals(EMPTY, lib.score.text)
    }

    @Test
    fun `a folder is STALE if any file below it is`() {
        val runs = listOf(entry("1", "lib/a/x.dart", watched = mapOf("lib/a.dart" to "old")) to report("lib/a/x.dart" to listOf("Killed")))
        val lib = nodes(view(discovery = nested, runs = runs)).single() as ExplorerFolder
        assertEquals(StaleReason.SOURCE_CHANGED, lib.staleness.reason)
        assertEquals(StaleReason.NO_RUN, (nodes(view(discovery = nested)).single() as ExplorerFolder).staleness.reason)
    }

    @Test
    fun `a folder node carries its files' related tests, so Run and Copy as prompt work on it`() {
        val a = (nodes(view(discovery = nested)).single() as ExplorerFolder).children.first() as ExplorerFolder
        assertEquals(listOf("test/x_test.dart", "test/y_test.dart"), a.tests.map { it.path })
        assertNull(a.testsNote)
        val settings = ExplorerRunSettings.settings("app", a.path, nested, setOf("test/y_test.dart"))!!
        assertEquals("lib/a", settings.target)
        assertEquals("test/x_test.dart", settings.tests)
        assertEquals(true, settings.testsRestricted)
    }

    private fun filtered(query: String, view: WorkspaceView = view(discovery = nested)) =
        ExplorerModel.filter(ExplorerModel.roots(listOf(view)), query)

    @Test
    fun `a search keeps matching files with their ancestor folders, ignoring case`() {
        assertEquals(listOf("lib", "  a", "    y.dart"), outline(filtered("A/Y").single().nodes))
    }

    @Test
    fun `a folder whose name matches keeps its whole subtree`() {
        assertEquals(listOf("lib", "  a", "    x.dart", "    y.dart"), outline(filtered("lib/a").single().nodes))
    }

    @Test
    fun `a filtered folder keeps the counts of all its files`() {
        val runs = listOf(entry("1", "lib/a") to report("lib/a/x.dart" to listOf("Killed"), "lib/a/y.dart" to List(9) { "Survived" }))
        val a = (filtered("x.dart", view(discovery = nested, runs = runs)).single().nodes.single() as ExplorerFolder).children.single() as ExplorerFolder
        assertEquals(1, a.children.size)
        assertEquals("10.00%", a.score.text)
    }

    @Test
    fun `an empty query restores the full tree`() {
        assertEquals(ExplorerModel.roots(listOf(view(discovery = nested))), filtered(""))
        assertEquals(ExplorerModel.roots(listOf(view(discovery = nested))), filtered("  "))
    }

    @Test
    fun `no match leaves no roots and an empty-state message`() {
        assertTrue(filtered("zzz").isEmpty())
        assertEquals("No targets match 'zzz'", ExplorerModel.emptyText("zzz"))
        assertNull(ExplorerModel.emptyText(""))
    }

    @Test
    fun `before the first load the tree says it is building, whatever the query`() {
        assertTrue(ExplorerModel.LOADING_HINT.isNotBlank() && ExplorerModel.LOADING_HINT != ExplorerModel.LOADING_TEXT)
        assertEquals(ExplorerModel.LOADING_TEXT, ExplorerModel.emptyText("", loading = true))
        assertEquals(ExplorerModel.LOADING_TEXT, ExplorerModel.emptyText("zzz", loading = true))
    }

    @Test
    fun `the filter applies to roots rebuilt after a run finishes`() {
        val before = filtered("y.dart")
        val runs = listOf(entry("1", "lib/a/y.dart") to report("lib/a/y.dart" to listOf("Killed")))
        val after = filtered("y.dart", view(discovery = nested, runs = runs))
        assertEquals(outline(before.single().nodes), outline(after.single().nodes))
        val y = ((after.single().nodes.single() as ExplorerFolder).children.single() as ExplorerFolder).children.single()
        assertEquals("100.00%", y.score.text)
    }

    private val pair = discovery(
        DiscoveredTarget("lib/a/x.dart", listOf(RelatedTest("test/x_test.dart", listOf("naming:dart")))),
        DiscoveredTarget("lib/a/y.dart", listOf(RelatedTest("test/y_test.dart", listOf("naming:dart")))),
        DiscoveredTarget("lib/a/z.dart", emptyList()),
    )

    @Test
    fun `run stale targets exactly the files that need a run and can run`() {
        val fresh = entry("1", "lib/a/x.dart", tests = ran("test/x_test.dart")) to report("lib/a/x.dart" to listOf("Killed"))
        val a = folderA(view(discovery = pair, runs = listOf(fresh), sourceHashes = unchangedTests))
        assertEquals("lib/a/y.dart", ExplorerBadges.staleTargets(listOf(a)))
        assertNull(ExplorerBadges.staleTargets(listOf(a.children.first { it.path == "lib/a/x.dart" })))
        assertEquals(RunSettingsFor("app", "lib/a/y.dart"), ExplorerRunSettings.staleSettings("app", listOf(a))?.let { RunSettingsFor(it.workspace!!, it.target!!) })
    }

    @Test
    fun `a multi-file run is a full run of each listed file, and the folder goes FRESH by roll-up`() {
        val both = entry("1", "lib/a/x.dart,lib/a/y.dart", tests = ran("test/x_test.dart", "test/y_test.dart")) to report("lib/a/x.dart" to listOf("Killed"), "lib/a/y.dart" to listOf("Survived"))
        val two = discovery(
            DiscoveredTarget("lib/a/x.dart", listOf(RelatedTest("test/x_test.dart", listOf("naming:dart")))),
            DiscoveredTarget("lib/a/y.dart", listOf(RelatedTest("test/y_test.dart", listOf("naming:dart")))),
        )
        val folder = folderA(view(discovery = two, runs = listOf(both), sourceHashes = unchangedTests))
        assertEquals(listOf(StaleReason.FRESH, StaleReason.FRESH), folder.children.map { it.staleness.reason })
        assertEquals(StaleReason.FRESH, folder.staleness.reason)
        assertEquals("0.00%", folder.children.single { it.path == "lib/a/y.dart" }.score.text)
        assertEquals(EMPTY, folder.score.text)
    }

    @Test
    fun `a multi-file run leaves an unlisted sibling NO_RUN, so the folder still needs a run`() {
        val one = entry("1", "lib/a/x.dart,lib/b.dart", tests = ran("test/x_test.dart")) to report("lib/a/x.dart" to listOf("Killed"))
        val folder = folderA(view(discovery = pair, runs = listOf(one), sourceHashes = unchangedTests))
        assertEquals(StaleReason.NO_RUN, folder.children.single { it.path == "lib/a/y.dart" }.staleness.reason)
        assertEquals(StaleReason.FRESH, folder.children.single { it.path == "lib/a/x.dart" }.staleness.reason)
        assertEquals(StaleReason.NO_RUN, folder.staleness.reason)
        assertEquals("1 not run · 1 no related tests", ExplorerBadges.rollUp(folder))
    }

    @Test
    fun `a Run stale run of discovery-selected tests is a full run, so its target goes FRESH`() {
        val stale = view(discovery = ticked)
        val request = request(ExplorerRunSettings.staleSettings("app", nodes(stale))!!)
        assertEquals("lib/a.dart", request.target)
        val run = entry("1", request.target, tests = ran(*request.tests!!.split(RunRequest.TESTS_SEPARATOR).toTypedArray())).copy(testsRestricted = request.testsRestricted, narrowed = request.narrowed)
        assertFalse(run.partial)
        val ran = view(discovery = ticked, runs = listOf(run to report("lib/a.dart" to listOf("Killed"))), sourceHashes = unchangedTests)
        assertEquals(StaleReason.FRESH, target(ran).staleness.reason)
    }

    @Test
    fun `a run with unticked tests is partial`() {
        val request = request(ExplorerRunSettings.settings("app", "lib/a.dart", ticked, unticked = setOf("test/b_test.dart"))!!)
        val run = entry("1", request.target).copy(testsRestricted = request.testsRestricted, narrowed = request.narrowed)
        assertTrue(run.partial)
    }

    @Test
    fun `an entry written before the narrowed flag keeps a restricted run partial`() {
        assertTrue(entry("1", "lib/a.dart").copy(testsRestricted = true, narrowed = null).partial)
    }

    private fun folderA(view: WorkspaceView) = (nodes(view).single() as ExplorerFolder).children.single() as ExplorerFolder

    private data class RunSettingsFor(val workspace: String, val target: String)

    @Test
    fun `a target whose newest row was discarded is neither outdated nor up to date`() {
        val run = entry("r1", "lib/a.dart").copy(finishedAtMillis = 1)
        val rows = { row: pl.rynasiewicz.mutationtesting.history.SkippedRow -> target(view(runs = listOf(run to report("lib/a.dart" to emptyList())), skipped = listOf(row))) }
        val hidden = rows(pl.rynasiewicz.mutationtesting.history.SkippedRow(pl.rynasiewicz.mutationtesting.history.SkippedRow.Kind.NEWER_PLUGIN, 5, "x", target = "lib/a.dart"))
        assertEquals(StaleReason.RUN_DISCARDED, hidden.staleness.reason)
        assertFalse(hidden.staleness.reason.stale)
        assertEquals("Last run unreadable", ExplorerStatus.presentation(ExplorerStatus.state(hidden.staleness.reason)).label)
        // another target's row, an older row and a row of unknown target do not claim this target
        assertTrue(rows(pl.rynasiewicz.mutationtesting.history.SkippedRow(pl.rynasiewicz.mutationtesting.history.SkippedRow.Kind.UNMIGRATABLE, 5, "x", target = "lib/other.dart")).staleness.reason != StaleReason.RUN_DISCARDED)
        assertTrue(rows(pl.rynasiewicz.mutationtesting.history.SkippedRow(pl.rynasiewicz.mutationtesting.history.SkippedRow.Kind.UNMIGRATABLE, 0, "x", target = "lib/a.dart")).staleness.reason != StaleReason.RUN_DISCARDED)
        assertTrue(rows(pl.rynasiewicz.mutationtesting.history.SkippedRow(pl.rynasiewicz.mutationtesting.history.SkippedRow.Kind.CORRUPT, 5, "x")).staleness.reason != StaleReason.RUN_DISCARDED)
    }

    @Test
    fun `offers the wizard only when listing targets failed`() {
        assertTrue(ExplorerModel.needsWizard(listOf(ExplorerRoot("cors", emptyList(), listOf("listTargets failed (exit 1); the adapter may be missing or not built")))))
        assertFalse(ExplorerModel.needsWizard(listOf(ExplorerRoot("cors", emptyList()))))
    }

    @Test
    fun `a setup problem hides the wizard only for its own workspace and banners follow root order`() {
        val failed = listOf("listTargets failed (exit 1); the adapter may be missing or not built")
        val a = ExplorerRoot("a", emptyList(), failed)
        val b = ExplorerRoot("b", emptyList(), failed)
        val problem = pl.rynasiewicz.mutationtesting.controller.SetupProblem.parse(listOf("BROKEN_INSTALL: S is incomplete (missing semver). d. Fix: npm ci"))!!
        assertFalse(ExplorerModel.needsWizard(listOf(a), mapOf("a" to problem)))
        assertTrue(ExplorerModel.needsWizard(listOf(a, b), mapOf("a" to problem)))
        assertEquals(listOf("a", "b"), ExplorerModel.setupBanners(listOf(a, b), mapOf("b" to problem, "a" to problem)).map { it.first })
        assertTrue(ExplorerModel.setupBanners(listOf(a), emptyMap()).isEmpty())
    }
}
