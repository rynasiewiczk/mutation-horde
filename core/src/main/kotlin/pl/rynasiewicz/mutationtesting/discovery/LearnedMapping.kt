package pl.rynasiewicz.mutationtesting.discovery

import com.fasterxml.jackson.databind.JsonNode
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.PathEscapesWorkspace
import pl.rynasiewicz.mutationtesting.report.ReportPaths
import java.nio.file.Files
import java.nio.file.Path

/**
 * How a report related a test to a source; a kill is the stronger evidence. Tools often record a single
 * killing test per mutant, so the rank orders labels only and never prunes a covering test.
 */
enum class LinkKind(val provenance: String) {
    COVERED("learned:covered"),
    KILLED("learned:killed"),
}

/** A source-test pair learned from stored reports; [stale] when the source changed since the run that taught it. */
data class LearnedLink(val source: String, val test: String, val kind: LinkKind, val stale: Boolean)

/** The learned links, sorted, and what was skipped on the way, for the output pane. */
data class Learning(val links: List<LearnedLink>, val problems: List<String>)

/**
 * Learns related tests from the reports a workspace's [HistoryStore] holds, so only runs it accepted
 * teach anything, links survive a restart and pruning a run drops what only it supported. Runs are
 * replayed oldest first: an unrestricted run (all mutants, all tests, not a subset rerun) that fully knows a
 * source's coverage (`coveredBy` present and every id of its `coveredBy` and `killedBy` resolved through
 * `testFiles`) replaces that source's links; any other run only adds.
 * Report file keys are rebased with `adapter.reportRoot`.
 */
class LearnedMapping(private val root: Path, reportRoot: String?) {
    private val paths = ReportPaths(root, reportRoot)
    private val workspace = root.toAbsolutePath().normalize()

    /** [watched] is the current watch fingerprint, compared with the teaching run's for staleness. */
    fun learn(history: HistoryStore, learn: Boolean, watched: Map<String, String>): Learning {
        if (!learn) return Learning(emptyList(), emptyList())
        val load = history.load()
        val problems = load.problems.toMutableList()
        val links = mutableMapOf<Pair<String, String>, Pair<LinkKind, HistoryEntry>>()
        for (entry in load.entries.reversed()) {
            val report = try {
                history.report(entry)
            } catch (e: Exception) {
                problems += "Run ${entry.runId}: its stored report could not be read: ${e.message}"
                continue
            }
            val run = runLinks(entry, report, problems) ?: continue
            // A run that chose its tests or mutants cannot tell a test that missed a source from one it never ran.
            val unrestricted = !entry.sampled && !entry.subset && !entry.testsRestricted
            if (unrestricted) {
                links.keys.removeIf { (source, test) -> source in run.covered && test !in run.links[source].orEmpty() }
            }
            for ((source, tests) in run.links) {
                for ((test, kind) in tests) {
                    val prior = links[source to test]?.first
                    links[source to test] = (if (!unrestricted && prior != null) maxOf(prior, kind) else kind) to entry
                }
            }
        }
        val learned = links.mapNotNull { (pair, taught) ->
            val (source, test) = pair
            if (!Files.isRegularFile(root.resolve(source)) || !Files.isRegularFile(root.resolve(test))) return@mapNotNull null
            val then = taught.second.watched[source]
            LearnedLink(source, test, taught.first, stale = then != null && then != watched[source])
        }
        return Learning(learned.sortedWith(compareBy({ it.source }, { it.test })), problems)
    }

    /** One run's links: source to test to kind, and the sources whose coverage it knows. */
    private class RunLinks(val links: Map<String, Map<String, LinkKind>>, val covered: Set<String>)

    private fun runLinks(entry: HistoryEntry, report: MutationReport, problems: MutableList<String>): RunLinks? {
        val testFiles = report.testFiles ?: return null
        val ids = testIds(testFiles, entry, problems)
        val links = mutableMapOf<String, MutableMap<String, LinkKind>>()
        val covered = mutableSetOf<String>()
        // A source with an id that did not resolve is not fully known: it may only gain links, never lose them.
        val partial = mutableSetOf<String>()
        var skipped = 0
        for (fileMutant in report.mutants) {
            val coveredBy = fileMutant.mutant.raw[COVERED_BY]
            val killedBy = fileMutant.mutant.raw[KILLED_BY]
            if (coveredBy == null && killedBy == null) continue
            val source = rebase(fileMutant.file, entry, problems) ?: continue
            if (coveredBy != null) covered += source
            val tests = links.getOrPut(source) { mutableMapOf() }
            for ((node, kind) in listOf(coveredBy to LinkKind.COVERED, killedBy to LinkKind.KILLED)) {
                node?.forEach { id ->
                    val test = ids[id.asText()]
                    if (test == null) {
                        skipped++
                        partial += source
                    } else {
                        tests.merge(test, kind, ::maxOf)
                    }
                }
            }
        }
        // An incomplete testFiles already says its ids are missing; only an unexplained gap is a problem.
        if (skipped > 0 && !report.testFilesIncomplete) {
            problems += "Run ${entry.runId}: skipped $skipped id(s) in $COVERED_BY or $KILLED_BY missing from $TEST_FILES"
        }
        return RunLinks(links, covered - partial)
    }

    private fun testIds(testFiles: JsonNode, entry: HistoryEntry, problems: MutableList<String>): Map<String, String> =
        testFiles.properties().flatMap { (key, file) ->
            val path = rebase(key, entry, problems) ?: return@flatMap emptyList()
            file.path(TESTS).map { it.path(ID).asText() to path }
        }.toMap()

    /** A report key as a workspace-relative `/` path, or null (with a problem) when it escapes the workspace. */
    private fun rebase(key: String, entry: HistoryEntry, problems: MutableList<String>): String? = try {
        workspace.relativize(paths.resolve(key)).joinToString(SEPARATOR)
    } catch (e: PathEscapesWorkspace) {
        problems += "Run ${entry.runId}: ${e.message}"
        null
    }

    private companion object {
        const val COVERED_BY = "coveredBy"
        const val KILLED_BY = "killedBy"
        const val TEST_FILES = "testFiles"
        const val TESTS = "tests"
        const val ID = "id"
        const val SEPARATOR = "/"
    }
}
