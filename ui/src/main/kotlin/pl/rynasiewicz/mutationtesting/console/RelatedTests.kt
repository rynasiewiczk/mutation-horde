package pl.rynasiewicz.mutationtesting.console

import com.fasterxml.jackson.databind.JsonNode
import pl.rynasiewicz.mutationtesting.decoration.ReportKeys
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.ReconciledRun

/** A test the report links to a mutant: its report file key, name, 1-based line when known, and whether it killed the mutant. */
data class RelatedTest(val file: String, val name: String, val line: Int?, val killed: Boolean)

/** A test file behind a target's mutants: its workspace path, the line of its test that killed most (null when unknown), and its total kills. */
data class TargetTest(val file: String, val line: Int?, val kills: Int)

/**
 * The tests a finished mutant names in `killedBy` (first) and `coveredBy`, resolved through the
 * report's `testFiles`. An id missing from `testFiles`, or a file [exists] rejects, is dropped, so
 * the menu never offers a test it cannot open.
 */
object RelatedTests {
    fun of(run: ReconciledRun, mutantId: String, exists: (String) -> Boolean): List<RelatedTest> {
        val raw = run.mutants.firstOrNull { it.mutant.mutant.id == mutantId }?.mutant?.mutant?.raw ?: return emptyList()
        val byId = index(run.testFiles ?: return emptyList())
        val killers = ids(raw["killedBy"])
        val seen = mutableSetOf<String>()
        return (killers + ids(raw["coveredBy"])).mapNotNull { id ->
            if (!seen.add(id)) return@mapNotNull null
            val (file, test) = byId[id] ?: return@mapNotNull null
            if (!exists(file)) return@mapNotNull null
            val line = line(test)
            RelatedTest(file, test.path("name").asText(id), line, killed = id in killers)
        }
    }

    /**
     * Every test file named by `killedBy`/`coveredBy` of the mutants in [path] (a file, or a folder
     * enclosing files), most kills first. Each file's line is that of its test with the most kills,
     * the earliest line on a tie. Report keys are mapped to workspace paths through [reportRoot].
     */
    fun forTarget(report: MutationReport, path: String, reportRoot: String?): List<TargetTest> {
        val byId = index(report.testFiles ?: return emptyList())
        val mutants = report.mutants.filter { ReportKeys.encloses(path, ReportKeys.toWorkspace(it.file, reportRoot)) }.map { it.mutant.raw }
        val kills = mutants.flatMap { ids(it["killedBy"]) }.groupingBy { it }.eachCount()
        val named = mutants.flatMap { ids(it["killedBy"]) + ids(it["coveredBy"]) }.distinct().mapNotNull { id -> byId[id]?.let { id to it } }
        return named.groupBy({ it.second.first }, { (id, entry) -> Triple(id, line(entry.second), kills[id] ?: 0) }).map { (file, tests) ->
            val top = tests.sortedWith(compareByDescending<Triple<String, Int?, Int>> { it.third }.thenBy { it.second ?: Int.MAX_VALUE }).first()
            TargetTest(ReportKeys.toWorkspace(file, reportRoot), top.second, tests.sumOf { it.third })
        }.sortedWith(compareByDescending<TargetTest> { it.kills }.thenBy { it.file })
    }

    private fun line(test: JsonNode): Int? = test.path("location").path("start").path("line").takeIf { it.isInt }?.asInt()

    private fun ids(node: JsonNode?): List<String> = node?.map { it.asText() }.orEmpty()

    private fun index(testFiles: JsonNode): Map<String, Pair<String, JsonNode>> =
        testFiles.properties().flatMap { (file, node) -> node.path("tests").map { it.path("id").asText() to (file to it) } }.toMap()
}
