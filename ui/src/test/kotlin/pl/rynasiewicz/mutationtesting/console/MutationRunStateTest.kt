package pl.rynasiewicz.mutationtesting.console

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.AdapterEvent
import pl.rynasiewicz.mutationtesting.controller.ChangedLines
import pl.rynasiewicz.mutationtesting.controller.ControllerRun
import pl.rynasiewicz.mutationtesting.controller.FileMutant
import pl.rynasiewicz.mutationtesting.controller.MutantResult
import pl.rynasiewicz.mutationtesting.controller.PartialReason
import pl.rynasiewicz.mutationtesting.controller.RunOutcome
import pl.rynasiewicz.mutationtesting.controller.RunResult
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.Reconciler

class MutationRunStateTest {
    private val events = mutableListOf<SmEvent>()

    private fun converter(workspace: Workspace = Workspace()) = SmEventConverter(workspace) { events += it }

    private fun mutant(id: String, status: String, file: String = ProtocolFixtures.FILE, line: Int = id.toIntOrNull() ?: 1, reason: String? = null): FileMutant {
        val node = ProtocolFixtures.mutant(id, line, status)
        reason?.let { node.put("statusReason", it) }
        return FileMutant(file, MutantResult.fromJson(node))
    }

    private inline fun <reified T : SmEvent> of() = events.filterIsInstance<T>()

    private fun outputs() = of<SmEvent.Output>().map { it.text }

    @Test
    fun `a partial run says why it stopped`() {
        fun finishedWith(outcome: RunOutcome): List<String> {
            events.clear()
            val tested = AdapterEvent.MutantTested(mutant("1", "Killed"))
            val converter = converter()
            converter.event(tested)
            val reconciled = Reconciler.reconcile(listOf(tested), null, false)
            converter.finish(MutationRunState.end(ControllerRun(RunResult(outcome, listOf(tested), invalid = false), reconciled, null), null))
            return outputs()
        }
        assertTrue("Partial run: no score. The adapter said: 3 mutant(s) left Pending" in finishedWith(RunOutcome.Partial(PartialReason.ADAPTER_REPORTED, 0, "r.json", "3 mutant(s) left Pending")))
        assertTrue("Run cancelled: no score" in finishedWith(RunOutcome.Partial(PartialReason.CANCELLED, null)))
        assertTrue("Run timed out: no score" in finishedWith(RunOutcome.Partial(PartialReason.TIMED_OUT, null)))
        assertTrue("The adapter ended without finishing the run (exit 3): no score" in finishedWith(RunOutcome.Partial(PartialReason.CRASHED, 3)))
    }

    @Test
    fun `a stopped run with no result also says why`() {
        val result = ControllerRun(RunResult(RunOutcome.Partial(PartialReason.TIMED_OUT, null), emptyList(), invalid = false), null, null)
        assertEquals(RunEnd.Stopped("Run timed out: no score"), MutationRunState.end(result, null))
        converter().finish(RunEnd.Stopped("Run timed out: no score"))
        assertTrue(SmEvent.RootLabel("partial") in events)
        assertTrue("Run timed out: no score" in outputs())
    }

    @Test
    fun `a crashed run whose adapter reported a broken install says so instead of no score`() {
        val warning = AdapterEvent.Warning("BROKEN_INSTALL: StrykerJS is installed but incomplete (missing semver). d. Fix: pnpm install\nStrykerJS failed: raw", null)
        val result = ControllerRun(RunResult(RunOutcome.Partial(PartialReason.CRASHED, 1), listOf(warning), invalid = false), null, null)
        assertEquals(RunEnd.Stopped("Mutation testing can't start: StrykerJS is installed but incomplete (missing semver)"), MutationRunState.end(result, null))
        val plain = ControllerRun(RunResult(RunOutcome.Partial(PartialReason.CRASHED, 1), listOf(AdapterEvent.Warning("StrykerJS failed: boom", null)), invalid = false), null, null)
        assertEquals(RunEnd.Stopped("The adapter ended without finishing the run (exit 1): no score"), MutationRunState.end(plain, null))
    }

    @Test
    fun `a diff run that cannot tell which source its changed tests cover is labelled as having no score`() {
        for (reason in ChangedLines.NO_SCORE_REASONS) {
            val result = ControllerRun(RunResult(RunOutcome.ConfigProblem(reason), emptyList(), invalid = false), null, null, skipped = reason)
            val end = MutationRunState.end(result, null, "lib", "main") as RunEnd.Skipped
            assertEquals(TESTS_CHANGED_NO_SCORE, end.label)
            events.clear()
            converter().finish(end)
            assertEquals(listOf("tests changed, no score"), of<SmEvent.RootLabel>().map { it.text })
        }
    }

    @Test
    fun `end maps outcomes that never reached run to NotStarted`() {
        for (outcome in listOf(RunOutcome.Busy, RunOutcome.ConfigProblem("x"), RunOutcome.PrepareFailed(2))) {
            val result = ControllerRun(RunResult(outcome, emptyList(), invalid = false), null, null)
            assertEquals(RunEnd.NotStarted, MutationRunState.end(result, null), outcome.toString())
        }
    }

    @Test
    fun `a skipped diff run is neither a config problem nor a missing score`() {
        val outcome = RunOutcome.ConfigProblem("nothing changed")
        val result = ControllerRun(RunResult(outcome, emptyList(), invalid = false), null, null, skipped = "nothing changed")
        val sentence = "No changed lines in lib since main; nothing to mutate."
        assertEquals(RunEnd.Skipped(sentence), MutationRunState.end(result, null, "lib", "main"))
        assertEquals(null, MutationRunState.problem(result))
        converter().finish(RunEnd.Skipped(sentence))
        assertTrue("No score" !in outputs())
        assertEquals(listOf("nothing to mutate"), of<SmEvent.RootLabel>().map { it.text })
        assertTrue(sentence in outputs())
    }

    @Test
    fun `a skipped diff run with changes outside the workspace names how many`() {
        val outcome = RunOutcome.ConfigProblem("nothing changed")
        val result = ControllerRun(RunResult(outcome, emptyList(), invalid = false), null, null, skipped = "nothing changed", outside = 3)
        val end = MutationRunState.end(result, null, "lib", "main") as RunEnd.Skipped
        assertTrue("(3 files changed outside this workspace)" in end.reason, end.reason)
    }

    @Test
    fun `a diff run where only tests changed says so with the base`() {
        val outcome = RunOutcome.ConfigProblem(ChangedLines.ONLY_TESTS_CHANGED)
        val result = ControllerRun(RunResult(outcome, emptyList(), invalid = false), null, null, skipped = ChangedLines.ONLY_TESTS_CHANGED)
        val end = MutationRunState.end(result, null, "lib", "main")
        assertEquals(RunEnd.Skipped("Only tests changed since main; no mutants on changed lines."), end)
    }
}
