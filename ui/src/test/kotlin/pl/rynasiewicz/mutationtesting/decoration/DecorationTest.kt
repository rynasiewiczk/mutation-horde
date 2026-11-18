package pl.rynasiewicz.mutationtesting.decoration

import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.controller.Location
import pl.rynasiewicz.mutationtesting.controller.Position
import pl.rynasiewicz.mutationtesting.controller.Watch
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.ScoreLevel
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.RunHistory
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.RunResolver
import java.nio.file.Path

class DecorationTest {
    @TempDir
    lateinit var root: Path

    private val text = "int a() => 1 + 2;\nint b() => 3;\n"
    private val hash = Watch.hash(text.toByteArray())
    private val thresholds = Thresholds(high = 80, low = 60)

    private fun at(line: Int, column: Int, endLine: Int, endColumn: Int) = Location(Position(line, column), Position(endLine, endColumn))

    /** , columns 1 to 4. */
    private fun report(vararg files: Pair<String, List<String>>, line: Int = 1): MutationReport {
        val tree = ProtocolFixtures.report("2")
        val template = tree["files"][ProtocolFixtures.FILE] as ObjectNode
        val out = (tree["files"] as ObjectNode).also { it.removeAll() }
        var id = 0
        files.forEach { (key, statuses) ->
            val file = template.deepCopy()
            val mutants = file.putArray("mutants") as ArrayNode
            statuses.forEach { mutants.add(ProtocolFixtures.mutant("${++id}", line, it)) }
            out.set<ObjectNode>(key, file)
        }
        return MutationReport.read(tree)
    }

    private class FakeHistory(val runs: List<Pair<HistoryEntry, MutationReport>>) : RunHistory {
        override val entries get() = runs.map { it.first }.sortedByDescending { it.runId }
        override fun report(entry: HistoryEntry) = runs.first { it.first == entry }.second
    }

    private fun entry(runId: String = "1", sampled: Boolean = false, watched: Map<String, String> = mapOf("lib/a.dart" to hash), subset: Boolean = false, target: String = "lib") =
        HistoryEntry(runId = runId, target = target, sampled = sampled, sampleSize = if (sampled) 20 else null, watched = watched, subset = subset)

    private fun history(vararg runs: Pair<HistoryEntry, MutationReport>) = FakeHistory(runs.toList())

    // Offsets: 1-based line and column, end exclusive, as the report schema defines.

    @Test
    fun `a location maps to document offsets with the end column exclusive`() {
        // Line 2 starts at offset 18; columns 1..4 on it cover "int".
        assertEquals(18 until 21, DocumentRanges.range(text, at(2, 1, 2, 4)))
        assertEquals("1 + 2", text.substring(DocumentRanges.range(text, at(1, 12, 1, 17))))
    }

    @Test
    fun `a range across lines spans them`() {
        assertEquals("2;\nint", text.substring(DocumentRanges.range(text, at(1, 16, 2, 4))))
    }

    @Test
    fun `a location past the end of the file is clamped, never throws`() {
        assertEquals(text.length until text.length, DocumentRanges.range(text, at(9, 1, 9, 5)))
        assertEquals(31 until 31, DocumentRanges.range(text, at(2, 40, 2, 50)))
        assertEquals(0 until 3, DocumentRanges.range(text, at(0, 0, 1, 4)))
        assertEquals(0 until 0, DocumentRanges.range("", at(1, 1, 1, 4)))
    }

    @Test
    fun `an end before the start collapses to an empty range`() {
        assertEquals(3 until 3, DocumentRanges.range(text, at(1, 4, 1, 2)))
    }

    // Highlights.

    @Test
    fun `only Survived and NoCoverage mutants are highlighted, NoCoverage with its own kind`() {
        val runs = history(entry() to report("lib/a.dart" to listOf("Killed", "Survived", "NoCoverage", "Timeout", "CompileError", "Ignored")))
        val highlights = SurvivorHighlights.of("lib/a.dart", text, hash, runs, null)
        assertEquals(listOf(HighlightKind.SURVIVED, HighlightKind.NO_COVERAGE), highlights.map { it.kind })
        assertEquals(0 until 3, highlights.first().range)
    }

    @Test
    fun `a newer folder run's survivors replace an older own run's after an edit`() {
        val own = entry("1", target = "lib/a.dart", watched = mapOf("lib/a.dart" to "before edit"))
        val folder = entry("2", target = "lib")
        val runs = history(own to report("lib/a.dart" to listOf("Killed")), folder to report("lib/a.dart" to listOf("Survived")))
        assertEquals(1, SurvivorHighlights.of("lib/a.dart", text, hash, runs, null).size)
        assertEquals("0.00%", FolderScores.label("lib/a.dart", runs, null, thresholds)!!.text)
    }

    @Test
    fun `highlights drop once the file's hash differs from the run's watched hash`() {
        val runs = history(entry() to report("lib/a.dart" to listOf("Survived")))
        assertTrue(SurvivorHighlights.of("lib/a.dart", text, Watch.hash("changed".toByteArray()), runs, null).isEmpty())
    }

    @Test
    fun `a run's report-file hashes drive highlights without any watch glob`() {
        val runs = history(entry(watched = emptyMap()).copy(sources = mapOf("lib/a.dart" to hash)) to report("lib/a.dart" to listOf("Survived")))
        assertEquals(1, SurvivorHighlights.of("lib/a.dart", text, hash, runs, null).size)
        assertTrue(SurvivorHighlights.of("lib/a.dart", text, Watch.hash("changed".toByteArray()), runs, null).isEmpty())
    }

    @Test
    fun `a file with no recorded hash is highlighted and labelled unverified, never hidden`() {
        val runs = history(entry(watched = emptyMap()) to report("lib/a.dart" to listOf("Survived")))
        val highlights = SurvivorHighlights.of("lib/a.dart", text, hash, runs, null)
        assertEquals(1, highlights.size)
        assertTrue(highlights.single().tooltip.contains("unverified"), highlights.single().tooltip)
    }

    @Test
    fun `a CRLF file maps to the same document offsets as its LF twin and keeps its highlights`() {
        val crlf = text.replace("\n", "\r\n")
        val crlfHash = Watch.hash(crlf.toByteArray())
        val runs = history(entry(watched = mapOf("lib/a.dart" to crlfHash)) to report("lib/a.dart" to listOf("Survived"), line = 2))
        val lf = SurvivorHighlights.of("lib/a.dart", text, crlfHash, runs, null)
        val raw = SurvivorHighlights.of("lib/a.dart", crlf, crlfHash, runs, null)
        assertEquals(1, lf.size)
        assertEquals(lf.map { it.range }, raw.map { it.range })
    }


    @Test
    fun `a sampled run's highlights are labelled with its size`() {
        val runs = history(entry(sampled = true) to report("lib/a.dart" to listOf("Survived")))
        assertTrue(SurvivorHighlights.of("lib/a.dart", text, hash, runs, null).single().tooltip.contains("sampled run, 20 mutants"))
        val full = history(entry() to report("lib/a.dart" to listOf("Survived")))
        assertTrue("sampled" !in SurvivorHighlights.of("lib/a.dart", text, hash, full, null).single().tooltip)
    }

    @Test
    fun `the newest run that holds the file is used, subset reruns aside`() {
        val runs = history(
            entry("1") to report("lib/a.dart" to listOf("Survived")),
            entry("2") to report("lib/b.dart" to listOf("Killed")),
            entry("3", subset = true) to report("lib/a.dart" to listOf("Killed")),
        )
        assertEquals(1, SurvivorHighlights.of("lib/a.dart", text, hash, runs, null).size)
    }

    @Test
    fun `report keys are rebased under reportRoot`() {
        val runs = history(entry(watched = mapOf("pkg/lib/a.dart" to hash), target = "pkg/lib") to report("lib/a.dart" to listOf("Survived")))
        assertEquals(1, SurvivorHighlights.of("pkg/lib/a.dart", text, hash, runs, "pkg").size)
    }

    // Folder scores.

    @Test
    fun `a folder's score sums its children's counts`() {
        val runs = history(entry() to report("lib/a.dart" to listOf("Killed"), "lib/b.dart" to List(9) { "Survived" }))
        val label = FolderScores.label("lib", runs, null, thresholds)!!
        assertEquals("10.00%", label.text)
        assertEquals(ScoreLevel.LOW, label.level)
        assertEquals("100.00%", FolderScores.label("lib/a.dart", runs, null, thresholds)!!.text)
    }

    @Test
    fun `a folder combines each file's newest run, so a newer file run replaces its slice of an older folder run`() {
        val runs = history(
            HistoryEntry(runId = "1", target = "lib") to report("lib/a.dart" to listOf("Killed"), "lib/b.dart" to listOf("Survived")),
            HistoryEntry(runId = "2", target = "lib/b.dart") to report("lib/b.dart" to listOf("Killed")),
        )
        assertEquals("100.00%", FolderScores.label("lib", runs, null, thresholds)!!.text)
    }

    @Test
    fun `a newer sampled run never replaces a file's score from an older full run`() {
        val runs = history(
            entry("1") to report("lib/a.dart" to listOf("Killed", "Killed", "Killed", "Survived")),
            entry("2", sampled = true) to report("lib/a.dart" to listOf("Survived")),
        )
        assertEquals("75.00%", FolderScores.label("lib/a.dart", runs, null, thresholds)!!.text)
        assertEquals("75.00%", FolderScores.label("lib", runs, null, thresholds)!!.text)
    }

    @Test
    fun `a sampled run is scored when no full run covers the path`() {
        val runs = history(entry("1", sampled = true) to report("lib/a.dart" to listOf("Killed", "Survived")))
        assertEquals("50.00% (sampled, 20 mutants)", FolderScores.label("lib/a.dart", runs, null, thresholds)!!.text)
    }

    @Test
    fun `a folder of full picks has an exact label`() {
        val runs = history(entry() to report("lib/a.dart" to listOf("Killed", "Survived"), "lib/b.dart" to listOf("Killed", "Survived")))
        assertEquals("50.00%", FolderScores.label("lib", runs, null, thresholds)!!.text)
    }

    @Test
    fun `a folder with one sampled pick is approximate even when a full run is newest`() {
        val runs = history(
            entry("2") to report("lib/b.dart" to listOf("Killed", "Survived")),
            entry("1", sampled = true) to report("lib/a.dart" to listOf("Killed", "Survived")),
        )
        assertEquals("50.00% (sampled, 20 mutants)", FolderScores.label("lib", runs, null, thresholds)!!.text)
    }

    @Test
    fun `a narrowed pick is excluded from the folder counts`() {
        val runs = history(
            entry("1") to report("lib/a.dart" to listOf("Killed", "Killed"), "lib/b.dart" to listOf("Killed")),
            HistoryEntry(runId = "2", target = "lib/a.dart", narrowed = true) to report("lib/a.dart" to listOf("Survived", "Survived")),
        )
        assertEquals("100.00%", FolderScores.label("lib", runs, null, thresholds)!!.text)
    }

    @Test
    fun `a folder with only narrowed runs is unscored`() {
        val runs = history(HistoryEntry(runId = "1", target = "lib", narrowed = true) to report("lib/a.dart" to listOf("Killed")))
        assertNull(FolderScores.label("lib", runs, null, thresholds))
        assertNull(FolderScores.label("lib/a.dart", runs, null, thresholds))
    }

    @Test
    fun `an empty denominator shows nothing`() {
        val runs = history(entry() to report("lib/a.dart" to listOf("Ignored", "CompileError")))
        assertNull(FolderScores.label("lib", runs, null, thresholds))
        assertNull(FolderScores.label("test", runs, null, thresholds))
        assertNull(FolderScores.label("lib", history(), null, thresholds))
    }

    @Test
    fun `a sibling folder with a shared prefix is not counted`() {
        val runs = history(entry() to report("lib/a.dart" to listOf("Killed"), "lib2/b.dart" to listOf("Survived")))
        assertEquals("100.00%", FolderScores.label("lib", runs, null, thresholds)!!.text)
    }

    @Test
    fun `runs on disjoint folders keep both folders' scores`() {
        val runs = history(
            HistoryEntry(runId = "1", target = "lib/a") to report("lib/a/x.dart" to listOf("Killed")),
            HistoryEntry(runId = "2", target = "lib/b") to report("lib/b/y.dart" to listOf("Survived")),
        )
        assertEquals("100.00%", FolderScores.label("lib/a", runs, null, thresholds)!!.text)
        assertEquals("100.00%", FolderScores.label("lib/a/x.dart", runs, null, thresholds)!!.text)
        assertEquals("0.00%", FolderScores.label("lib/b", runs, null, thresholds)!!.text)
    }

    @Test
    fun `a newer enclosing run wins over a path's older own run`() {
        val runs = history(
            HistoryEntry(runId = "1", target = "lib/a") to report("lib/a/x.dart" to listOf("Killed")),
            HistoryEntry(runId = "2", target = "lib") to report("lib/a/x.dart" to listOf("Survived")),
        )
        assertEquals("0.00%", FolderScores.label("lib/a", runs, null, thresholds)!!.text)
        assertEquals("2", RunResolver.resolve(runs, runs.entries, "lib/a", null)!!.runId)
        assertEquals("2", RunResolver.resolve(runs, runs.entries, "lib/a/x.dart", null)!!.runId)
    }

    @Test
    fun `an enclosing run that does not hold the path is skipped`() {
        val runs = history(
            HistoryEntry(runId = "1", target = "lib") to report("lib/a/x.dart" to listOf("Killed")),
            HistoryEntry(runId = "2", target = "lib") to report("lib/b/y.dart" to listOf("Survived")),
        )
        assertEquals("1", RunResolver.resolve(runs, runs.entries, "lib/a", null)!!.runId)
        assertNull(RunResolver.resolve(runs, runs.entries, "test", null))
    }

    // Report keys.

    @Test
    fun `a file maps to its workspace path with slash separators`() {
        assertEquals("lib/sub/a.dart", ReportKeys.workspacePath(root.resolve("lib").resolve("sub").resolve("a.dart"), root))
        assertEquals("", ReportKeys.workspacePath(root, root))
        assertNull(ReportKeys.workspacePath(root.parent.resolve("other.dart"), root))
    }

    @Test
    fun `report keys match case-sensitively below the workspace root`() {
        assertEquals("lib/A.dart", ReportKeys.workspacePath(root.resolve("lib/A.dart"), root))
        val runs = history(entry(watched = mapOf("lib/A.dart" to hash)) to report("lib/a.dart" to listOf("Survived")))
        assertTrue(SurvivorHighlights.of("lib/A.dart", text, hash, runs, null).isEmpty())
    }

    @Test
    fun `a report key and a workspace path convert both ways through reportRoot`() {
        assertEquals("pkg/lib/a.dart", ReportKeys.toWorkspace("lib/a.dart", "pkg"))
        assertEquals("lib/a.dart", ReportKeys.toWorkspace("lib/a.dart", null))
        assertEquals("lib/a.dart", ReportKeys.toReport("pkg/lib/a.dart", "pkg"))
        assertNull(ReportKeys.toReport("other/lib/a.dart", "pkg"))
        assertNull(ReportKeys.toReport("PKG/lib/a.dart", "pkg"))
    }
}
