package pl.rynasiewicz.mutationtesting.cli

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import com.fasterxml.jackson.databind.node.ObjectNode
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.controller.FileMutant
import pl.rynasiewicz.mutationtesting.controller.MutantResult
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.report.Metrics
import pl.rynasiewicz.mutationtesting.report.MutantState
import pl.rynasiewicz.mutationtesting.report.ReconciledRun
import pl.rynasiewicz.mutationtesting.report.RunMutant

class GateDecisionTest {
    private fun metrics(killed: Int = 0, survived: Int = 0, noCoverage: Int = 0, compileError: Int = 0, runtimeError: Int = 0, ignored: Int = 0) = Metrics(
        mapOf(
            MutantStatus.Killed to killed,
            MutantStatus.Survived to survived,
            MutantStatus.NoCoverage to noCoverage,
            MutantStatus.CompileError to compileError,
            MutantStatus.RuntimeError to runtimeError,
            MutantStatus.Ignored to ignored,
        ),
    )

    private fun decide(
        m: Metrics,
        breakAt: Int? = 70,
        covered: Boolean = false,
        sampled: Boolean = false,
    ) = GateDecision.decide(m, breakAt, covered, sampled)

    @Test
    fun `score at the break passes`() {
        val d = decide(metrics(killed = 7, survived = 3))
        assertEquals(0, d.exitCode)
        assertEquals("score 70.00 >= break 70", d.reason)
    }

    @Test
    fun `score below the break fails with 2`() {
        val d = decide(metrics(killed = 69, survived = 31))
        assertEquals(2, d.exitCode)
        assertEquals("score 69.00 < break 70", d.reason)
    }

    @Test
    fun `no valid mutants is no score and never passes`() {
        val d = decide(metrics(compileError = 4))
        assertEquals(3, d.exitCode)
        assertEquals("no score: no valid mutants", d.reason)
    }

    @Test
    fun `no break threshold passes and says so`() {
        val d = decide(metrics(killed = 1, survived = 9), breakAt = null)
        assertEquals(0, d.exitCode)
        assertEquals("score 10.00 (no break threshold)", d.reason)
    }

    @Test
    fun `no break threshold with no score still exits 3`() {
        assertEquals(3, decide(metrics(compileError = 2), breakAt = null).exitCode)
    }

    @Test
    fun `a sampled run still gates and says sampled`() {
        val pass = decide(metrics(killed = 10), sampled = true)
        assertEquals(0, pass.exitCode)
        assertTrue(pass.reason.endsWith("(sampled)"))
        val fail = decide(metrics(killed = 1, survived = 9), sampled = true)
        assertEquals(2, fail.exitCode)
        assertTrue(fail.reason.endsWith("(sampled)"))
    }

    @Test
    fun `covered score leaves out NoCoverage`() {
        val m = metrics(killed = 8, survived = 2, noCoverage = 10)
        assertEquals(2, decide(m).exitCode)
        val d = decide(m, covered = true)
        assertEquals(0, d.exitCode)
        assertEquals("covered score 80.00 >= break 70", d.reason)
    }

    @Test
    fun `covered score is null when nothing is covered`() {
        assertEquals(3, decide(metrics(noCoverage = 5), covered = true).exitCode)
    }

    @Test
    fun `a diff run with no mutant at all passes and claims no coverage`() {
        val d = GateDecision.decideDiff(metrics(), breakAt = 80, coveredScore = false)
        assertEquals(0, d.exitCode)
        assertEquals("no mutants on the changed lines (no coverage claimed)", d.reason)
    }

    @Test
    fun `a diff run with only compile errors or ignored mutants passes and names why`() {
        val d = GateDecision.decideDiff(metrics(compileError = 2, ignored = 1), breakAt = 80, coveredScore = false)
        assertEquals(0, d.exitCode)
        assertTrue(d.reason.contains("2 compile errors, 1 ignored"), d.reason)
    }

    @Test
    fun `a diff run whose only mutants are runtime errors has no score, as a full run`() {
        val d = GateDecision.decideDiff(metrics(runtimeError = 3), breakAt = 80, coveredScore = false)
        assertEquals(3, d.exitCode)
        assertEquals(3, decide(metrics(runtimeError = 3)).exitCode)
    }

    @Test
    fun `a diff run with break 0 never fails`() {
        assertEquals(0, GateDecision.decideDiff(metrics(killed = 1, survived = 1), breakAt = 0, coveredScore = false).exitCode)
    }

    @Test
    fun `covered score in a diff run needs the minimum count of covered mutants, not of valid ones`() {
        val d = GateDecision.decideDiff(metrics(survived = 1, noCoverage = 4), breakAt = 50, coveredScore = true)
        assertEquals(2, d.exitCode)
        assertTrue(d.reason.contains("fewer than ${GateDecision.MIN_DIFF_MUTANTS}"), d.reason)
        assertEquals(0, GateDecision.decideDiff(metrics(killed = 4, survived = 1, noCoverage = 4), breakAt = 80, coveredScore = true).exitCode)
        assertEquals(2, GateDecision.decideDiff(metrics(killed = 4, survived = 1, noCoverage = 4), breakAt = 81, coveredScore = true).exitCode)
    }

    @Test
    fun `a diff run with nothing undetected passes whatever the break`() {
        assertEquals(0, GateDecision.decideDiff(metrics(killed = 2), breakAt = 100, coveredScore = false).exitCode)
    }

    @Test
    fun `a diff run below the minimum mutant count fails on any survivor, not on a score`() {
        val d = GateDecision.decideDiff(metrics(killed = 3, survived = 1), breakAt = 10, coveredScore = false)
        assertEquals(2, d.exitCode)
        assertTrue(d.reason.contains("fewer than ${GateDecision.MIN_DIFF_MUTANTS}"))
    }

    @Test
    fun `a diff run at the minimum count is gated on the score`() {
        assertEquals(0, GateDecision.decideDiff(metrics(killed = 4, survived = 1), breakAt = 80, coveredScore = false).exitCode)
        assertEquals(2, GateDecision.decideDiff(metrics(killed = 4, survived = 1), breakAt = 81, coveredScore = false).exitCode)
    }

    @Test
    fun `a diff run without a break never fails`() {
        assertEquals(0, GateDecision.decideDiff(metrics(survived = 3), breakAt = null, coveredScore = false).exitCode)
    }

    @Test
    fun `covered score ignores NoCoverage in a small diff run`() {
        assertEquals(0, GateDecision.decideDiff(metrics(killed = 2, noCoverage = 1), breakAt = 50, coveredScore = true).exitCode)
        assertEquals(2, GateDecision.decideDiff(metrics(killed = 2, noCoverage = 1), breakAt = 50, coveredScore = false).exitCode)
    }

    private fun reported(status: String, reason: String? = null): RunMutant {
        val node = ConfigJson.read(
            """{"id":"m","mutatorName":"x","status":"$status","location":{"start":{"line":1,"column":1},"end":{"line":1,"column":2}}}""",
        ) as ObjectNode
        reason?.let { node.put("statusReason", it) }
        return RunMutant(FileMutant("lib/a.dart", MutantResult.fromJson(node)), MutantState.REPORTED)
    }

    @Test
    fun `a mutant tested despite an ignore counts as Ignored in a diff run, a real runtime error does not`() {
        val run = ReconciledRun(
            listOf(reported("RuntimeError", "${GateDecision.IGNORE_GUARD_REASON} lib/a.dart:3"), reported("RuntimeError", "boom"), reported("Killed")),
            partial = false, sampled = false, lost = 0, added = 0, changed = 0,
        )
        val metrics = GateDecision.diffMetrics(run)!!
        assertEquals(1, metrics.count(MutantStatus.Ignored))
        assertEquals(1, metrics.count(MutantStatus.RuntimeError))
        assertEquals(null, GateDecision.diffMetrics(run.copy(partial = true)))
    }
}
