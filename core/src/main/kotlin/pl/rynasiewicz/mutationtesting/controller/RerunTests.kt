package pl.rynasiewicz.mutationtesting.controller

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

    /** The JSON list of test ids the adapter's `--flaky` file holds. */
    fun flakyJson(ids: Collection<String>): String =
        ids.joinToString(",", "[", "]") { "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" }

    /** The baseline's killers among [killers] that are not in [run]: the mutant was detected before by a test this re-run does not run. */
    fun missingKillers(killers: List<String>, run: List<String>): List<String> = killers.filter { it !in run }.distinct()
}
