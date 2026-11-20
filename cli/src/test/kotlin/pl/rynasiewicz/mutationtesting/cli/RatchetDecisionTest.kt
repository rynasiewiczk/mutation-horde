package pl.rynasiewicz.mutationtesting.cli

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.controller.RunFingerprint
import pl.rynasiewicz.mutationtesting.history.HistoryEntry

class RatchetDecisionTest {
    private val killed = MutantStatus.Killed
    private val survived = MutantStatus.Survived

    private fun entry(
        runId: String,
        vararg statuses: Pair<String, MutantStatus>,
        fingerprint: RunFingerprint? = null,
        sampled: Boolean = false,
        target: String? = "lib",
    ) = HistoryEntry(runId = runId, target = target, stableIds = true, statuses = mapOf(*statuses), fingerprint = fingerprint, sampled = sampled)

    @Test
    fun `nothing newly survived and drop within the limit passes`() {
        val out = RatchetDecision.decide(entry("b", "a" to killed, "b" to survived), entry("c", "a" to killed, "b" to survived), maxDrop = 1.0)
        assertEquals(0, out.decision.exitCode)
        assertTrue(out.newlySurvived.isEmpty())
    }

    @Test
    fun `a newly survived mutant fails with 5 and is listed`() {
        val out = RatchetDecision.decide(entry("b", "a" to killed, "b" to killed), entry("c", "a" to killed, "b" to survived), maxDrop = null)
        assertEquals(5, out.decision.exitCode)
        assertEquals(listOf("b"), out.newlySurvived)
    }

    @Test
    fun `a score drop over the maximum fails with 5 and one within it passes`() {
        val baseline = entry("b", "a" to killed, "b" to killed)
        val current = entry("c", "a" to killed, "b" to survived)
        val over = RatchetDecision.decide(baseline, current, maxDrop = 10.0)
        assertEquals(5, over.decision.exitCode)
        assertTrue(over.decision.reason.contains("dropped 50.00 points > max 10.00"), over.decision.reason)
        // The newly survived mutant still fails the ratchet whatever the allowed drop.
        assertEquals(5, RatchetDecision.decide(baseline, current, maxDrop = 50.0).decision.exitCode)
    }

    @Test
    fun `a missing baseline is 6`() {
        val out = RatchetDecision.decide(null, entry("c", "a" to killed), maxDrop = null)
        assertEquals(6, out.decision.exitCode)
        assertTrue(out.decision.reason.contains("no baseline"))
    }

    @Test
    fun `a different fingerprint warns but still compares`() {
        val out = RatchetDecision.decide(
            entry("b", "a" to killed, fingerprint = RunFingerprint(mapOf("k" to "1"))),
            entry("c", "a" to survived, fingerprint = RunFingerprint(mapOf("k" to "2"))),
            maxDrop = null,
        )
        assertEquals(5, out.decision.exitCode)
        assertEquals(1, out.warnings.size)
        assertTrue(out.warnings.single().contains("fingerprint"))
    }

    @Test
    fun `a subset run compares only the shared mutants`() {
        val baseline = entry("b", "a" to killed, "b" to survived, "c" to survived)
        val subset = entry("c", "a" to killed, sampled = true)
        assertEquals(0, RatchetDecision.decide(baseline, subset, maxDrop = 0.0).decision.exitCode)
    }

    @Test
    fun `latest-full picks the newest full run of the target and a run id picks that run`() {
        val entries = listOf(
            entry("4", "a" to killed, sampled = true),
            entry("3", "a" to killed, target = "other"),
            entry("2", "a" to killed),
            entry("1", "a" to survived),
        )
        assertEquals("2", RatchetDecision.resolveBaseline("latest-full", "lib", entries)?.runId)
        assertEquals("1", RatchetDecision.resolveBaseline("1", "lib", entries)?.runId)
        assertNull(RatchetDecision.resolveBaseline("nope", "lib", entries))
    }
}
