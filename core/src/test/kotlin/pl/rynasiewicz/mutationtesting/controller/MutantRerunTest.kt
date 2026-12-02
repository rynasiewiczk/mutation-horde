package pl.rynasiewicz.mutationtesting.controller

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutationReport
import java.nio.file.Files
import java.nio.file.Path

class MutantRerunTest {
    private val finished = RunOutcome.Finished("report.json", 0)

    private fun mutant(status: String, vararg killedBy: String): MutantResult {
        val node: ObjectNode = ProtocolFixtures.mutant("m1", 1, status)
        if (killedBy.isNotEmpty()) node.putArray("killedBy").also { a -> killedBy.forEach(a::add) }
        return MutantResult.fromJson(node)
    }

    private fun judge(
        tested: MutantResult?, outcome: RunOutcome = finished, partial: Boolean = false,
        flaky: Set<String> = emptySet(), names: Map<String, List<String>> = emptyMap(),
    ) = MutantRerun.judge(outcome, partial, tested, flaky, names)

    @Test
    fun `every status has an outcome and keeps its underlying status`() {
        assertEquals(MutantRerun.Detected(MutantStatus.Killed), judge(mutant("Killed", "t1")))
        assertEquals(MutantRerun.Detected(MutantStatus.Killed), judge(mutant("Killed")), "a kill with no killedBy is still detected")
        assertEquals(MutantRerun.Survived(), judge(mutant("Survived")))
        assertEquals(MutantRerun.Detected(MutantStatus.Timeout), judge(mutant("Timeout")))
        val noCoverage = judge(mutant("NoCoverage")) as MutantRerun.Inconclusive
        assertEquals("no selected test reached it", noCoverage.why)
        assertEquals(MutantStatus.NoCoverage, noCoverage.status)
        for (status in listOf(MutantStatus.CompileError, MutantStatus.RuntimeError, MutantStatus.Ignored)) {
            val verdict = judge(mutant(status.name)) as MutantRerun.Inconclusive
            assertEquals(status, verdict.status)
            assertTrue(status.name in verdict.why, verdict.why)
        }
    }

    @Test
    fun `a kill by flaky tests alone is inconclusive, by id or by name, with no statusReason`() {
        val flaky = setOf("a")
        val names = mapOf("t1" to listOf("a", "test/a_test.dart: a"), "t2" to listOf("b", "test/a_test.dart: b"))
        val only = judge(mutant("Killed", "t1"), flaky = flaky, names = names) as MutantRerun.Inconclusive
        assertEquals(MutantStatus.Killed, only.status)
        assertTrue("flaky" in only.why, only.why)
        assertTrue(judge(mutant("Killed", "a"), flaky = flaky) is MutantRerun.Inconclusive, "a flaky id")
        assertEquals(MutantRerun.Detected(MutantStatus.Killed), judge(mutant("Killed", "t1", "t2"), flaky = flaky, names = names))
        assertTrue(judge(mutant("Killed", "t1"), flaky = setOf("test/a_test.dart: a"), names = names) is MutantRerun.Inconclusive, "the file: name form")
    }

    @Test
    fun `test names resolve from a testFiles node whose ids differ from another report's`() {
        val testFiles = ConfigJson.read("""{"test/a_test.dart":{"tests":[{"id":"x9","name":"a"}]}}""")
        val names = MutantRerun.testNames(testFiles)
        assertEquals(listOf("a", "test/a_test.dart: a"), names["x9"])
        assertTrue(judge(mutant("Killed", "x9"), flaky = setOf("a"), names = names) is MutantRerun.Inconclusive)
        assertEquals(emptyMap<String, List<String>>(), MutantRerun.testNames(null))
    }

    @Test
    fun `no result is inconclusive with the not-rerun text`() {
        val none = judge(null) as MutantRerun.Inconclusive
        assertTrue(none.noResult)
        assertEquals(MutantRerun.NO_RERUN_RESULT, none.message)
        assertTrue(none.status == null)
    }

    @Test
    fun `a partial, cancelled, failed or misconfigured run is inconclusive whatever result it carries`() {
        val killed = mutant("Killed", "t1")
        assertTrue(judge(killed, partial = true) is MutantRerun.Inconclusive)
        for (outcome in listOf(
            RunOutcome.Partial(PartialReason.CANCELLED, null), RunOutcome.Partial(PartialReason.TIMED_OUT, null), RunOutcome.Partial(PartialReason.CRASHED, 3),
            RunOutcome.PrepareFailed(2), RunOutcome.ConfigProblem("bad"), RunOutcome.Busy,
        )) {
            assertTrue(judge(killed, outcome = outcome) is MutantRerun.Inconclusive, outcome.toString())
        }
        assertEquals("bad", (judge(null, RunOutcome.ConfigProblem("bad")) as MutantRerun.Inconclusive).why)
        assertTrue("Re-run inconclusive: " in (judge(killed, partial = true) as MutantRerun.Inconclusive).message)
    }

    private val noLaunch = ProcessLauncher { _, _, _ -> error("nothing may launch") }
    private val lock = object : EditorLock {
        override fun lock(files: List<Path>) = Unit
        override fun unlock(files: List<Path>) = Unit
    }
    private val workspace = Workspace(name = "app", adapter = Adapter(run = listOf("run")))
    private val report = MutationReport.read(ProtocolFixtures.report("2", ProtocolFixtures.mutant("m1", 1, "Survived")))
    private val found = FileMutant(report.files.keys.single(), report.mutants.single().mutant)
    private val context = RunContext(Path.of("."), emptyMap(), { null })

    private fun run(mutant: FileMutant?, entry: HistoryEntry = HistoryEntry(), cancel: CancelToken = CancelToken()) =
        MutantRerun.run(CommandRunner(noLaunch, RunSlots(), lock), workspace, context, RecordingObserver(), cancel, report, mutant, entry, emptySet(), null) {}

    @Test
    fun `nothing runs for a mutant missing from the stored report, with no recorded test, or after cancel`() {
        assertEquals("it is not in the stored report", (run(null) as MutantRerun.Inconclusive).why)
        assertEquals("no test is recorded for it", (run(found) as MutantRerun.Inconclusive).why)
        val cancel = CancelToken().also { it.cancel() }
        assertEquals("the run was interrupted", (run(found, cancel = cancel) as MutantRerun.Inconclusive).why)
    }
}
