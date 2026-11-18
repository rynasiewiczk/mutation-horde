package pl.rynasiewicz.mutationtesting.cli

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.report.Metrics

class GateDecisionTest {
    private fun metrics(killed: Int = 0, survived: Int = 0, noCoverage: Int = 0, compileError: Int = 0) = Metrics(
        mapOf(
            MutantStatus.Killed to killed,
            MutantStatus.Survived to survived,
            MutantStatus.NoCoverage to noCoverage,
            MutantStatus.CompileError to compileError,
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
    fun `a diff run with no valid mutant passes and says no coverage`() {
        val d = GateDecision.decideDiff(metrics(compileError = 1), breakAt = 80, coveredScore = false)
        assertEquals(0, d.exitCode)
        assertTrue(d.reason.contains("no coverage"))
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
}
