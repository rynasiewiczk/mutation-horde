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

    private fun diff(m: Metrics, max: Int? = 0, covered: Boolean = false) = GateDecision.decideDiff(m, max, covered)

    @Test
    fun `a diff run with no mutant at all passes and claims no coverage`() {
        val d = diff(metrics())
        assertEquals(0, d.exitCode)
        assertEquals("no mutants on the changed lines (no coverage claimed)", d.reason)
    }

    @Test
    fun `a diff run with only compile errors or ignored mutants passes and names why`() {
        val d = diff(metrics(compileError = 2, ignored = 1))
        assertEquals(0, d.exitCode)
        assertTrue(d.reason.contains("2 compile errors, 1 ignored"), d.reason)
    }

    @Test
    fun `a diff run whose only mutants are runtime errors has no score, as a full run`() {
        assertEquals(3, diff(metrics(runtimeError = 3)).exitCode)
        assertEquals(3, decide(metrics(runtimeError = 3)).exitCode)
    }

    @Test
    fun `max survivors 0 fails on one survivor`() {
        val d = diff(metrics(killed = 5, survived = 1), max = 0)
        assertEquals(GateDecision.OVER_MAX_SURVIVORS, d.exitCode)
        assertEquals("diff gate: 1 undetected on changed lines > max 0", d.reason)
    }

    @Test
    fun `the count is compared with the maximum, equal passes`() {
        assertEquals(0, diff(metrics(killed = 1, survived = 1, noCoverage = 1), max = 2).exitCode)
        assertEquals(2, diff(metrics(killed = 1, survived = 2, noCoverage = 1), max = 2).exitCode)
    }

    @Test
    fun `covered score counts Survived only`() {
        val m = metrics(killed = 2, survived = 1, noCoverage = 3)
        assertEquals(0, diff(m, max = 1, covered = true).exitCode)
        assertEquals(2, diff(m, max = 1, covered = false).exitCode)
    }

    @Test
    fun `Killed Timeout compile runtime and ignored never count`() {
        val m = Metrics(mapOf(MutantStatus.Killed to 2, MutantStatus.Timeout to 2, MutantStatus.CompileError to 2, MutantStatus.RuntimeError to 2, MutantStatus.Ignored to 2))
        assertEquals(0, diff(m, max = 0).exitCode)
    }

    @Test
    fun `a diff run without a maximum is not gated and says how many are undetected`() {
        val d = diff(metrics(killed = 1, survived = 2, noCoverage = 1), max = null)
        assertEquals(0, d.exitCode)
        assertEquals("diff run not gated: 3 undetected on changed lines", d.reason)
    }

    private fun reported(status: String, reason: String? = null, line: Int = 1, mutator: String = "x", replacement: String? = null, state: MutantState = MutantState.REPORTED): RunMutant {
        val node = ConfigJson.read(
            """{"id":"m$line$mutator","mutatorName":"$mutator","status":"$status","location":{"start":{"line":$line,"column":1},"end":{"line":$line,"column":2}}}""",
        ) as ObjectNode
        reason?.let { node.put("statusReason", it) }
        replacement?.let { node.put("replacement", it) }
        return RunMutant(FileMutant("lib/a.dart", MutantResult.fromJson(node)), state)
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

    private val dot = "·"

    private fun mixedRun() = ReconciledRun(
        listOf(
            reported("Survived", line = 3, mutator = "a", replacement = "false"),
            reported("NoCoverage", line = 4, mutator = "b"),
            reported("Killed", line = 5, mutator = "c"),
            reported("Timeout", line = 6, mutator = "d"),
            reported("CompileError", line = 7, mutator = "e"),
            reported("Ignored", line = 8, mutator = "f"),
            reported("Survived", line = 9, mutator = "g", state = MutantState.LOST),
        ),
        partial = false, sampled = false, lost = 0, added = 0, changed = 0,
    )

    @Test
    fun `survivors lists exactly the counted mutants, with the replacement only when there is one`() {
        assertEquals(listOf("lib/a.dart:3 $dot a $dot false", "lib/a.dart:4 $dot b"), GateDecision.survivors(mixedRun(), coveredScore = false))
        assertEquals(listOf("lib/a.dart:3 $dot a $dot false"), GateDecision.survivors(mixedRun(), coveredScore = true))
        assertEquals(emptyList<String>(), GateDecision.survivors(mixedRun().copy(partial = true), coveredScore = false))
    }

    @Test
    fun `the listed survivors are as many as the gate counts`() {
        for (covered in listOf(false, true)) {
            val run = mixedRun()
            val listed = GateDecision.survivors(run, covered).size
            val reason = GateDecision.decideDiff(GateDecision.diffMetrics(run)!!, maxSurvivors = null, coveredScore = covered).reason
            assertEquals("diff run not gated: $listed ${if (covered) "surviving" else "undetected"} on changed lines", reason)
        }
    }

    @Test
    fun `the covered count is labelled surviving`() {
        val d = diff(metrics(survived = 2, noCoverage = 3), max = 1, covered = true)
        assertEquals("diff gate: 2 surviving on changed lines > max 1", d.reason)
    }
}
