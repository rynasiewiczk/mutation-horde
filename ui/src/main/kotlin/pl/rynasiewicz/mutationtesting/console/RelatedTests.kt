package pl.rynasiewicz.mutationtesting.console

import com.fasterxml.jackson.databind.JsonNode
import pl.rynasiewicz.mutationtesting.report.ReconciledRun

/** A test the report links to a mutant: its report file key, name, 1-based line when known, and whether it killed the mutant. */
data class RelatedTest(val file: String, val name: String, val line: Int?, val killed: Boolean)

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
            val line = test.path("location").path("start").path("line").takeIf { it.isInt }?.asInt()
            RelatedTest(file, test.path("name").asText(id), line, killed = id in killers)
        }
    }

    private fun ids(node: JsonNode?): List<String> = node?.map { it.asText() }.orEmpty()

    private fun index(testFiles: JsonNode): Map<String, Pair<String, JsonNode>> =
        testFiles.properties().flatMap { (file, node) -> node.path("tests").map { it.path("id").asText() to (file to it) } }.toMap()
}
