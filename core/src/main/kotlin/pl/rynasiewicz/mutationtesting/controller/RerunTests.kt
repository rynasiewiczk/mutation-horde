package pl.rynasiewicz.mutationtesting.controller

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import pl.rynasiewicz.mutationtesting.discovery.Discovery

/** What a one-mutant re-run needs beyond its mutant: which tests to run and the flaky tests to tolerate. Pure. */
object RerunTests {
    /**
     * The tests that covered the mutant when its report names them ([covering]); otherwise the run's own tests for
     * [file] (what `used` records by provenance), since an adapter such as dart_mutant records no coverage. When
     * provenance matches nothing the whole run's tests are used: a superset still gives the mutant a fair chance to die.
     */
    fun forMutant(file: String, covering: List<String>, used: Map<String, UsedTest>?): List<String> {
        if (covering.isNotEmpty()) return covering
        val tests = used.orEmpty()
        val own = tests.filterValues { test -> test.provenance.any { it == UsedTests.ALL || it == Discovery.ALWAYS || it == file || file.startsWith(it.trimEnd('/') + "/") } }.keys
        return own.ifEmpty { tests.keys }.sorted()
    }

    /**
     * The `testFiles` files that hold the [covering] ids. Empty when any id is not listed (an adapter such as PIT lists only
     * the tests it can resolve to a file), so [forMutant] falls back to a superset rather than running fewer tests than covered.
     */
    fun coveringFiles(covering: Set<String>, testFiles: JsonNode?): List<String> {
        if (covering.isEmpty() || testFiles == null) return emptyList()
        val byId = testFiles.properties().flatMap { (file, node) -> node.path("tests").map { it.path("id").asText() to file } }.toMap()
        if (covering.any { it !in byId }) return emptyList()
        return covering.map { byId.getValue(it) }.distinct().sorted()
    }

    /** The body of the `MUTATION_RERUN` file: `{"id", "original", "flaky": [...]}`; `flaky` is `[]` when empty, never absent. */
    fun signalJson(target: RerunTarget): String {
        val factory = JsonNodeFactory.instance
        val node = factory.objectNode().put("id", target.id).put("original", target.original)
        val flaky = node.putArray("flaky")
        target.flaky.forEach(flaky::add)
        return ObjectMapper().writeValueAsString(node)
    }

    /** The baseline's killers among [killers] that are not in [run]: the mutant was detected before by a test this re-run does not run. */
    fun missingKillers(killers: List<String>, run: List<String>): List<String> = killers.filter { it !in run }.distinct()
}
