package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.SourceFiles
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.ReusedFile

class ReuseTest {
    private val file = "lib/a.dart"
    private val test = "test/a_test.dart"
    private val other = "test/b_test.dart"
    private val config = mapOf(Fingerprint.RUN_ARGV to "run", "describe.ignoreFile" to "i1")
    private val digest = "c1"
    private val closure = Closure(setOf(file, test, "test/fake.dart"), digest)

    private fun entry(
        sources: Map<String, String> = mapOf(file to "s1"),
        tests: Map<String, UsedTest> = mapOf(test to UsedTest("t1", listOf("import")), other to UsedTest("o1", listOf("import"))),
        manifests: Map<String, String> = mapOf("pubspec.lock" to "m1"),
        fingerprint: Map<String, String>? = config,
        sampled: Boolean = false,
        subset: Boolean = false,
        audit: Boolean = false,
        narrowed: Boolean = false,
    ) = HistoryEntry(
        runId = "1", target = file, sources = sources, tests = tests, manifests = manifests, closureVersion = Closures.VERSION,
        fingerprint = fingerprint?.let(::RunFingerprint), sampled = sampled, subset = subset, audit = audit,
        narrowed = narrowed, stableIds = true,
    )

    private fun prior(vararg mutants: PriorMutant, closure: String? = digest) =
        mapOf(file to PriorFile(mutants.toList().ifEmpty { listOf(PriorMutant(MutantStatus.Survived)) }, closure))

    private fun now(
        hashes: Map<String, String> = mapOf(file to "s1", test to "t1", other to "o1"),
        fingerprint: Map<String, String> = config,
        manifests: Map<String, String> = mapOf("pubspec.lock" to "m1"),
    ) = CurrentInputs(fingerprint = fingerprint, manifests = manifests, hashFiles = { wanted -> hashes.filterKeys { it in wanted } })

    private fun inputs(closure: Closure? = this.closure, tests: Set<String> = setOf(test)) = mapOf(file to FileInputs(tests, closure))

    private fun plan(
        last: HistoryEntry? = entry(),
        priorFiles: Map<String, PriorFile> = prior(),
        current: CurrentInputs = now(),
        files: Map<String, FileInputs> = inputs(),
    ) = reusePlan(last, priorFiles, current, files)

    private fun assertRetest(reason: RetestReason, plan: ReusePlan) = assertEquals(reason, plan.reasonFor(file))

    @Test
    fun `all hashes equal reuses the file`() {
        assertEquals(listOf(file), plan().reused)
    }

    @Test
    fun `a changed source is re-tested for source`() {
        assertRetest(RetestReason.SOURCE, plan(current = now(hashes = mapOf(file to "s2", test to "t1", other to "o1"))))
    }

    @Test
    fun `a changed related test is re-tested for tests`() {
        assertRetest(RetestReason.TESTS, plan(current = now(hashes = mapOf(file to "s1", test to "t2", other to "o1"))))
    }

    @Test
    fun `a newly related test is re-tested for tests`() {
        val added = "test/new_test.dart"
        val hashes = mapOf(file to "s1", test to "t1", added to "n1")
        assertRetest(RetestReason.TESTS, plan(current = now(hashes = hashes), files = inputs(tests = setOf(test, added))))
    }

    @Test
    fun `a changed manifest re-tests every file`() {
        val two = inputs() + ("lib/b.dart" to FileInputs(setOf(test), closure))
        val result = plan(current = now(manifests = mapOf("pubspec.lock" to "m2")), files = two)
        assertEquals(listOf(RetestReason.MANIFEST, RetestReason.MANIFEST), two.keys.map { result.reasonFor(it) })
    }

    @Test
    fun `a changed fingerprint re-tests every file`() {
        val two = inputs() + ("lib/b.dart" to FileInputs(setOf(test), closure))
        val result = plan(current = now(fingerprint = config + (Fingerprint.RUN_ARGV to "other")), files = two)
        assertEquals(listOf(RetestReason.SETTINGS, RetestReason.SETTINGS), two.keys.map { result.reasonFor(it) })
    }

    @Test
    fun `a fingerprint key missing now is a settings mismatch`() {
        assertRetest(RetestReason.SETTINGS, plan(current = now(fingerprint = mapOf(Fingerprint.RUN_ARGV to "run"))))
    }

    @Test
    fun `an entry without a recorded fingerprint is re-tested for settings`() {
        assertRetest(RetestReason.SETTINGS, plan(last = entry(fingerprint = null)))
    }

    @Test
    fun `a partial previous run is never a reuse source`() {
        listOf(entry(sampled = true), entry(subset = true), entry(audit = true), entry(narrowed = true)).forEach {
            assertRetest(RetestReason.NO_PRIOR, plan(last = it))
        }
    }

    @Test
    fun `no previous run re-tests`() {
        assertRetest(RetestReason.NO_PRIOR, plan(last = null))
    }

    @Test
    fun `a file the previous run did not cover re-tests`() {
        assertRetest(RetestReason.NO_PRIOR, plan(priorFiles = emptyMap()))
    }

    @Test
    fun `Timeout and RuntimeError results are never reused`() {
        listOf(MutantStatus.Timeout, MutantStatus.RuntimeError).forEach {
            assertRetest(RetestReason.STATUS, plan(priorFiles = prior(PriorMutant(MutantStatus.Killed, setOf(test)), PriorMutant(it))))
        }
    }

    @Test
    fun `a changed import closure re-tests for deps`() {
        assertRetest(RetestReason.DEPS, plan(files = inputs(closure = closure.copy(digest = "c2"))))
    }

    @Test
    fun `an entry in another closure version reads as no entry`() {
        assertRetest(RetestReason.NO_PRIOR, plan(last = entry().copy(closureVersion = "")))
        assertRetest(RetestReason.NO_PRIOR, plan(last = entry().copy(closureVersion = "d0")))
    }

    @Test
    fun `a missing import graph re-tests for deps`() {
        assertRetest(RetestReason.DEPS, plan(files = inputs(closure = null)))
        assertRetest(RetestReason.DEPS, plan(priorFiles = prior(closure = null)))
    }

    @Test
    fun `Killed survives a change to a test that did not kill it`() {
        val killed = prior(PriorMutant(MutantStatus.Killed, setOf(test)))
        val hashes = mapOf(file to "s1", test to "t1", other to "o2")
        assertEquals(listOf(file), plan(priorFiles = killed, current = now(hashes = hashes), files = inputs(tests = setOf(test, other))).reused)
    }

    private val dartReport = pl.rynasiewicz.mutationtesting.report.MutationReport.read(
        """{"schemaVersion":"2","thresholds":{"high":80,"low":60},
          "testFiles":{"$test":{"tests":[{"id":"t1","name":"a"}]},"$other":{"tests":[{"id":"t2","name":"b"}]}},
          "files":{"$file":{"language":"dart","source":"x","mutants":[{"id":"1","mutatorName":"M","status":"Killed",
            "location":{"start":{"line":1,"column":1},"end":{"line":1,"column":2}},"killedBy":["t1"]}]}}}""",
    )

    @Test
    fun `a report with killedBy and no coveredBy reuses a killed file while an unrelated test changes`() {
        val priorFiles = priorFilesOf(entry().copy(closureDigests = mapOf(file to digest)), dartReport, null)
        assertEquals(setOf(test), priorFiles.getValue(file).mutants.single().killedBy)
        val unrelated = mapOf(file to "s1", test to "t1", other to "o2")
        assertEquals(listOf(file), plan(priorFiles = priorFiles, current = now(hashes = unrelated), files = inputs(tests = setOf(test, other))).reused)
        val killerChanged = mapOf(file to "s1", test to "t2", other to "o1")
        assertRetest(RetestReason.TESTS, plan(priorFiles = priorFiles, current = now(hashes = killerChanged)))
    }

    @Test
    fun `Killed is re-tested when its killing test changed or is gone`() {
        val killed = prior(PriorMutant(MutantStatus.Killed, setOf(test)))
        assertRetest(RetestReason.TESTS, plan(priorFiles = killed, current = now(hashes = mapOf(file to "s1", test to "t2", other to "o1"))))
        assertRetest(RetestReason.TESTS, plan(priorFiles = killed, current = now(hashes = mapOf(file to "s1", other to "o1"))))
    }

    @Test
    fun `Killed without a recorded killing test is re-tested once a test changed`() {
        val killed = prior(PriorMutant(MutantStatus.Killed))
        val hashes = mapOf(file to "s1", test to "t1", other to "o2")
        assertRetest(RetestReason.TESTS, plan(priorFiles = killed, current = now(hashes = hashes), files = inputs(tests = setOf(test, other))))
    }

    @Test
    fun `Survived is re-tested when any related test changed`() {
        val survived = prior(PriorMutant(MutantStatus.Survived), PriorMutant(MutantStatus.NoCoverage))
        val hashes = mapOf(file to "s1", test to "t1", other to "o2")
        assertRetest(RetestReason.TESTS, plan(priorFiles = survived, current = now(hashes = hashes), files = inputs(tests = setOf(test, other))))
    }

    @Test
    fun `an unrestricted run depends on every test`() {
        val all = mapOf(test to UsedTest("t1", listOf(UsedTests.ALL)), other to UsedTest("o1", listOf(UsedTests.ALL)))
        assertEquals(listOf(file), plan(last = entry(tests = all)).reused)
        val hashes = mapOf(file to "s1", test to "t1", other to "o2")
        assertRetest(RetestReason.TESTS, plan(last = entry(tests = all), current = now(hashes = hashes)))
    }

    @Test
    fun `Killed is re-tested when its killing test was deleted and discovery no longer returns it`() {
        val killed = prior(PriorMutant(MutantStatus.Killed, setOf(test)))
        val hashes = mapOf(file to "s1", other to "o1")
        assertRetest(RetestReason.TESTS, plan(priorFiles = killed, current = now(hashes = hashes), files = inputs(tests = setOf(other))))
    }

    @Test
    fun `a removed test of a single-file run is a change`() {
        val hashes = mapOf(file to "s1", test to "t1")
        assertRetest(RetestReason.TESTS, plan(current = now(hashes = hashes), files = inputs(tests = setOf(test))))
    }

    @Test
    fun `a previous run that is not comparable is never a source`() {
        assertRetest(RetestReason.NO_PRIOR, plan(last = entry().copy(stableIds = false, keyVersion = "")))
    }

    @Test
    fun `CompileError and Ignored results are reused`() {
        val settled = prior(PriorMutant(MutantStatus.CompileError), PriorMutant(MutantStatus.Ignored))
        assertEquals(listOf(file), plan(priorFiles = settled).reused)
    }

    @Test
    fun `a changed watched file outside the closure re-tests`() {
        val last = entry().copy(watched = mapOf("assets/x.json" to "w1"))
        val changed = now().copy(watched = mapOf("assets/x.json" to "w2"))
        assertRetest(RetestReason.DEPS, plan(last = last, current = changed))
    }

    @Test
    fun `a changed watched file inside the closure or in another target file is judged elsewhere`() {
        val last = entry().copy(watched = mapOf("test/fake.dart" to "f1", "lib/b.dart" to "b1"))
        val changed = now().copy(watched = mapOf("test/fake.dart" to "f1", "lib/b.dart" to "b2"))
        val two = inputs() + ("lib/b.dart" to FileInputs(setOf(test), closure))
        assertEquals(listOf(file), plan(last = last, current = changed, files = two).reused)
        val inClosure = now().copy(watched = mapOf("test/fake.dart" to "f2", "lib/b.dart" to "b1"))
        assertEquals(listOf(file), plan(last = last, current = inClosure, files = two).reused)
    }

    @Test
    fun `a file reused five times is re-tested and one reused four times is not`() {
        fun carried(hops: Int) = mapOf(file to PriorFile(listOf(PriorMutant(MutantStatus.Survived)), digest, ReusedFile("0", hops, 1)))
        assertRetest(RetestReason.HOPS, plan(priorFiles = carried(MAX_REUSE_HOPS)))
        assertEquals(listOf(file), plan(priorFiles = carried(MAX_REUSE_HOPS - 1)).reused)
    }

    @Test
    fun `a run is verified since the oldest of its reused files`() {
        val reused = mapOf(file to ReusedFile("0", 1, 50))
        assertEquals(50L, HistoryEntry(startedAtMillis = 100, reused = reused).verifiedSinceMillis)
        assertEquals(100L, HistoryEntry(startedAtMillis = 100).verifiedSinceMillis)
        assertEquals(70L, HistoryEntry(finishedAtMillis = 70).verifiedSinceMillis)
    }

    @Test
    fun `the dependency check measures from the oldest reused verification`() {
        val last = entry().copy(startedAtMillis = 100, reused = mapOf(file to ReusedFile("0", 1, 50)))
        val deps = DepsCheck(setOf(file), 1, { listOf("lib/dep.dart") }, { _, since -> since < 60 })
        assertEquals(StaleReason.DEPS_MAYBE, staleness(last, now(), running = false, deps = deps).reason)
        assertEquals(StaleReason.FRESH, staleness(last.copy(reused = null), now(), running = false, deps = deps).reason)
    }

    @Test
    fun `the summary names no file when every file kept its results`() {
        assertEquals("Reused 2 of 2 files", ReuseSummary(2, 2).text())
    }

    @Test
    fun `the summary says one file has no mutants to reuse without implying failure`() {
        assertEquals(
            "Reused 1 of 2 files; 1 file has no mutants to reuse and is tested again every run: lib/barrel.dart",
            ReuseSummary(1, 2, listOf("lib/barrel.dart")).text(),
        )
    }

    @Test
    fun `the summary names every file up to the cap, sorted`() {
        val names = listOf("e", "c", "a", "d", "b").map { "lib/$it.dart" }
        assertEquals(ReuseSummary.NAMED, names.size)
        assertEquals(
            "Reused 0 of 6 files; 5 files have no mutants to reuse and are tested again every run: lib/a.dart, lib/b.dart, lib/c.dart, lib/d.dart, lib/e.dart",
            ReuseSummary(0, 6, names).text(),
        )
    }

    @Test
    fun `the summary names the first few past the cap and counts the rest`() {
        val names = listOf("f", "e", "c", "a", "d", "b").map { "lib/$it.dart" }
        assertEquals(
            "Reused 0 of 7 files; 6 files have no mutants to reuse and are tested again every run: lib/a.dart, lib/b.dart, lib/c.dart, lib/d.dart, lib/e.dart and 1 more",
            ReuseSummary(0, 7, names).text(),
        )
    }

    @Test
    fun `a source file is judged by the discovery rule`() {
        val workspace = Workspace(name = "app", sources = SourceFiles(include = listOf("lib/**/*.dart"), exclude = listOf("lib/gen/**")))
        assertTrue(isSourceFile(workspace, "lib/a.dart"))
        assertTrue(!isSourceFile(workspace, "lib/gen/a.dart"))
        assertTrue(!isSourceFile(workspace, "test/a_test.dart"))
        assertTrue(isSourceFile(Workspace(name = "app"), "anything.txt"))
    }
}
