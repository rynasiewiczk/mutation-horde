package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.report.MutationReport

/**
 * How reuse judges a file's tests: every closure is seeded with the file and every test the run uses, so the tests are
 * judged by closure equality alone (ADR 0030). Closures are built by [ReuseWiring.closure] over a real import graph, so a
 * test that is a member changes the digest the way it does in a run.
 */
class ReuseTestRulesTest {
    private val file = "src/a.ts"
    private val test = "test/a.test.ts"
    private val other = "test/b.test.ts"
    private val third = "test/c.test.ts"
    private val base = "test/base.ts"
    private val graph = mapOf(file to emptyList(), test to listOf(file, base), other to listOf(file), third to listOf(file), base to emptyList())
    private val config = mapOf(Fingerprint.RUN_ARGV to "run")
    private val before = mapOf(file to "s1", test to "t1", other to "o1", third to "c1", base to "b1")
    private val reusable = listOf(MutantStatus.Killed, MutantStatus.Survived, MutantStatus.NoCoverage, MutantStatus.CompileError, MutantStatus.Ignored)

    private fun closure(seeds: Set<String>, hashes: Map<String, String>, graph: Map<String, List<String>> = this.graph, of: String = file) =
        ReuseWiring.closure(graph, of, seeds) { wanted -> hashes.filterKeys { it in wanted } }

    private fun entry(used: Set<String>, provenance: String = "import", target: String = file, digests: Map<String, String>? = null) = HistoryEntry(
        runId = "1", target = target, sources = before.filterKeys { it.startsWith("src/") },
        tests = used.associateWith { UsedTest(before.getValue(it), listOf(provenance)) },
        manifests = emptyMap(), closureVersion = Closures.VERSION, fingerprint = RunFingerprint(config), stableIds = true,
        closureDigests = digests,
    )

    private fun now(hashes: Map<String, String>, allTests: List<String> = emptyList()) =
        CurrentInputs(fingerprint = config, allTests = allTests, hashFiles = { wanted -> hashes.filterKeys { it in wanted } })

    private fun prior(status: MutantStatus, seeds: Set<String>) = mapOf(file to PriorFile(listOf(PriorMutant(status)), closure(seeds, before)!!.digest))

    /** The decision for [file] when the previous run used [was] and this one uses [seeds] over [after]. */
    private fun decide(status: MutantStatus, was: Set<String>, seeds: Set<String>, after: Map<String, String> = before, graph: Map<String, List<String>> = this.graph) =
        reusePlan(entry(was), mapOf(file to PriorFile(listOf(PriorMutant(status)), closure(was, before, graph)!!.digest)), now(after),
            mapOf(file to FileInputs(setOf(test), closure(seeds, after, graph)))).decisions.getValue(file)

    private fun report(testFiles: String, killer: String) = MutationReport.read(
        """{"schemaVersion":"2","thresholds":{"high":80,"low":60},$testFiles
          "files":{"$file":{"language":"typescript","source":"x","mutants":[{"id":"1","mutatorName":"M","status":"Killed",
            "location":{"start":{"line":1,"column":1},"end":{"line":1,"column":2}},"killedBy":["$killer"]}]}}}""",
    )

    private val pitKiller = "shop.BTest.[engine:junit-jupiter]/[class:shop.BTest]/[method:kills()]"

    @Test
    fun `every reusable status is reused and Timeout, RuntimeError and Pending are retested when nothing changed`() {
        reusable.forEach { assertEquals(ReuseDecision.Reuse, decide(it, setOf(test), setOf(test)), it.name) }
        listOf(MutantStatus.Timeout, MutantStatus.RuntimeError, MutantStatus.Pending).forEach {
            assertEquals(ReuseDecision.Retest(RetestReason.STATUS), decide(it, setOf(test), setOf(test)), it.name)
        }
    }

    @Test
    fun `an all-Killed file with intact killers is retested for deps when a used test that killed nothing changes`() {
        val seeds = setOf(test, other)
        assertEquals(ReuseDecision.Retest(RetestReason.DEPS), decide(MutantStatus.Killed, seeds, seeds, before + (other to "o2")))
    }

    @Test
    fun `resolved killers on an unrestricted run no longer keep an all-Killed file when a test outside its own tests changes`() {
        val seeds = setOf(test, other)
        val stryker = report(""""testFiles":{"$test":{"tests":[{"id":"k1","name":"a"}]},"$other":{"tests":[{"id":"k2","name":"b"}]}},""", "k1")
        val prior = priorFilesOf(entry(seeds, UsedTests.ALL, digests = mapOf(file to closure(seeds, before)!!.digest)), stryker, null)
        val after = before + (other to "o2")
        val plan = reusePlan(entry(seeds, UsedTests.ALL), prior, now(after, listOf(test, other)), mapOf(file to FileInputs(setOf(test), closure(seeds, after))))
        assertEquals(RetestReason.DEPS, plan.reasonFor(file))
    }

    @Test
    fun `a killer id the report's testFiles cannot resolve is reused when the closure is unchanged`() {
        val seeds = setOf(test)
        val prior = priorFilesOf(entry(seeds, digests = mapOf(file to closure(seeds, before)!!.digest)), report("", pitKiller), null)
        val plan = reusePlan(entry(seeds), prior, now(before), mapOf(file to FileInputs(seeds, closure(seeds, before))))
        assertEquals(listOf(file), plan.reused)
    }

    @Test
    fun `a single-file run whose used test was removed retests for deps`() {
        assertEquals(ReuseDecision.Retest(RetestReason.DEPS), decide(MutantStatus.Survived, setOf(test, other), setOf(test), before - other))
    }

    @Test
    fun `on a multi-file target a file killed only by another file's unresolved test is retested when that test is edited`() {
        val b = "src/b.ts"
        val testB = "test/b.test.ts"
        val two = mapOf(file to emptyList(), b to emptyList(), test to listOf(file), testB to listOf(b, file))
        val hashes = mapOf(file to "s1", b to "s2", test to "t1", testB to "o1")
        val seeds = setOf(test, testB)
        val last = entry(seeds, target = "$file,$b", digests = mapOf(file to closure(seeds, hashes, two)!!.digest)).copy(sources = mapOf(file to "s1", b to "s2"))
        val prior = priorFilesOf(last, report("", pitKiller), null)
        fun plan(after: Map<String, String>) = reusePlan(last, prior, now(after), mapOf(file to FileInputs(setOf(test), closure(seeds, after, two)))).reasonFor(file)
        assertEquals(null, plan(hashes))
        assertEquals(RetestReason.DEPS, plan(hashes + (testB to "o2")))
    }

    @Test
    fun `the base class of a killer that is not the file's own test is a closure member, so editing it retests`() {
        val otherBase = "test/other_base.ts"
        val inherited = graph + (other to listOf(file, otherBase)) + (otherBase to emptyList())
        val hashes = before + (otherBase to "ob1")
        val seeds = setOf(test, other)
        val last = entry(seeds)
        val prior = mapOf(file to PriorFile(listOf(PriorMutant(MutantStatus.Killed)), closure(seeds, hashes, inherited)!!.digest))
        fun reason(after: Map<String, String>) =
            reusePlan(last, prior, now(after), mapOf(file to FileInputs(setOf(test), closure(seeds, after, inherited)))).reasonFor(file)
        assertEquals(false, otherBase in closure(setOf(test), hashes, inherited)!!.paths)
        assertEquals(null, reason(hashes))
        assertEquals(RetestReason.DEPS, reason(hashes + (otherBase to "ob2")))
    }

    @Test
    fun `on a package-level graph a test joining or leaving the run's test set retests, an equal seed list reuses`() {
        val pkg = mapOf(file to listOf(test, other), test to listOf(file, other), other to listOf(file, test))
        val one = setOf(test)
        val both = setOf(test, other)
        assertEquals(closure(one, before, pkg)!!.paths, closure(both, before, pkg)!!.paths)
        assertEquals(ReuseDecision.Retest(RetestReason.DEPS), decide(MutantStatus.Survived, one, both, graph = pkg))
        assertEquals(ReuseDecision.Retest(RetestReason.DEPS), decide(MutantStatus.Survived, both, one, graph = pkg))
        val unrestricted = UsedTests.select(false, emptyMap(), listOf(test, other))!!.keys
        assertEquals(ReuseDecision.Retest(RetestReason.DEPS), decide(MutantStatus.Killed, one, unrestricted, graph = pkg))
        assertEquals(ReuseDecision.Reuse, decide(MutantStatus.Killed, both, unrestricted, graph = pkg))
    }

    @Test
    fun `a test edited, added or removed in the run's test set retests every status, restricted or unrestricted`() {
        val restricted = UsedTests.select(true, mapOf(test to listOf("import"), other to listOf("import")), emptyList())!!.keys
        val unrestricted = UsedTests.select(false, emptyMap(), listOf(test, other))!!.keys
        for (seeds in listOf(restricted, unrestricted)) {
            for (status in reusable) {
                val deps = ReuseDecision.Retest(RetestReason.DEPS)
                assertEquals(deps, decide(status, seeds, seeds, before + (other to "o2")), "edited $status")
                assertEquals(deps, decide(status, seeds, seeds + third), "added $status")
                assertEquals(deps, decide(status, seeds, seeds - other, before - other), "removed $status")
            }
        }
    }

    @Test
    fun `an unknown or empty test set or a seed missing from the graph gives no closure and retests for deps`() {
        assertEquals(null, closure(emptySet(), before))
        assertEquals(null, closure(setOf(test, "test/gone.test.ts"), before))
        val plan = reusePlan(entry(setOf(test)), prior(MutantStatus.Killed, setOf(test)), now(before), mapOf(file to FileInputs(setOf(test), null)))
        assertEquals(RetestReason.DEPS, plan.reasonFor(file))
    }

    @Test
    fun `an entry in closure version d1 reads as no entry`() {
        assertEquals("d2", Closures.VERSION)
        val plan = reusePlan(entry(setOf(test)).copy(closureVersion = "d1"), prior(MutantStatus.Killed, setOf(test)), now(before),
            mapOf(file to FileInputs(setOf(test), closure(setOf(test), before))))
        assertEquals(RetestReason.NO_PRIOR, plan.reasonFor(file))
    }
}
