package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.report.MutationReport

/**
 * How reuse judges a file's tests, with closures built by [ReuseWiring.closure] over a real import graph so a test that
 * is a closure member changes the digest the way it does in a run.
 */
class ReuseTestRulesTest {
    private val file = "src/a.ts"
    private val test = "test/a.test.ts"
    private val other = "test/b.test.ts"
    private val graph = mapOf(file to emptyList(), test to listOf(file), other to listOf(file))
    private val config = mapOf(Fingerprint.RUN_ARGV to "run")
    private val before = mapOf(file to "s1", test to "t1", other to "o1")

    private fun closure(seeds: Set<String>, hashes: Map<String, String>) =
        ReuseWiring.closure(graph, file, seeds) { wanted -> hashes.filterKeys { it in wanted } }

    private fun entry(provenance: String = "import", digest: String? = null) = HistoryEntry(
        runId = "1", target = file, sources = mapOf(file to "s1"),
        tests = mapOf(test to UsedTest("t1", listOf(provenance)), other to UsedTest("o1", listOf(provenance))),
        manifests = emptyMap(), closureVersion = Closures.VERSION, fingerprint = RunFingerprint(config), stableIds = true,
        closureDigests = digest?.let { mapOf(file to it) },
    )

    private fun now(hashes: Map<String, String>, allTests: List<String> = emptyList()) =
        CurrentInputs(fingerprint = config, allTests = allTests, hashFiles = { wanted -> hashes.filterKeys { it in wanted } })

    private fun report(testFiles: String, killer: String) = MutationReport.read(
        """{"schemaVersion":"2","thresholds":{"high":80,"low":60},$testFiles
          "files":{"$file":{"language":"typescript","source":"x","mutants":[{"id":"1","mutatorName":"M","status":"Killed",
            "location":{"start":{"line":1,"column":1},"end":{"line":1,"column":2}},"killedBy":["$killer"]}]}}}""",
    )

    @Test
    fun `an all-Killed file with intact killers is retested for deps when a related test that killed nothing changes`() {
        val seeds = setOf(test, other)
        val prior = mapOf(file to PriorFile(listOf(PriorMutant(MutantStatus.Killed, setOf(test))), closure(seeds, before)!!.digest))
        val after = before + (other to "o2")
        val plan = reusePlan(entry(), prior, now(after), mapOf(file to FileInputs(seeds, closure(seeds, after))))
        assertEquals(RetestReason.DEPS, plan.reasonFor(file))
    }

    @Test
    fun `resolved killers on a prior unrestricted run keep an all-Killed file when a test outside its own tests changes`() {
        val seeds = setOf(test)
        val stryker = report(""""testFiles":{"$test":{"tests":[{"id":"k1","name":"a"}]},"$other":{"tests":[{"id":"k2","name":"b"}]}},""", "k1")
        val prior = priorFilesOf(entry(UsedTests.ALL, closure(seeds, before)!!.digest), stryker, null)
        assertEquals(setOf(test), prior.getValue(file).mutants.single().killedBy)
        val after = before + (other to "o2")
        val plan = reusePlan(entry(UsedTests.ALL), prior, now(after, listOf(test, other)), mapOf(file to FileInputs(seeds, closure(seeds, after))))
        assertEquals(listOf(file), plan.reused)
    }

    @Test
    fun `a killer id the report's testFiles cannot resolve retests for tests although nothing changed`() {
        val seeds = setOf(test)
        val pit = report("", "shop.ATest.[engine:junit-jupiter]/[class:shop.ATest]/[method:kills()]")
        val prior = priorFilesOf(entry(digest = closure(seeds, before)!!.digest), pit, null)
        val plan = reusePlan(entry(), prior, now(before), mapOf(file to FileInputs(seeds, closure(seeds, before))))
        assertEquals(RetestReason.TESTS, plan.reasonFor(file))
    }

    @Test
    fun `a single-file run whose used test was removed retests for tests`() {
        val seeds = setOf(test)
        val prior = mapOf(file to PriorFile(listOf(PriorMutant(MutantStatus.Survived)), closure(seeds, before)!!.digest))
        val after = before - other
        val plan = reusePlan(entry(), prior, now(after), mapOf(file to FileInputs(seeds, closure(seeds, after))))
        assertEquals(RetestReason.TESTS, plan.reasonFor(file))
    }
}
