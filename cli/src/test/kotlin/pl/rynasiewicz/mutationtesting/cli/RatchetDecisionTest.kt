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
        narrowed: Boolean? = null,
        partialRun: Boolean = false,
        subset: Boolean = false,
    ) = HistoryEntry(runId = runId, target = target, stableIds = true, statuses = mapOf(*statuses), fingerprint = fingerprint, sampled = sampled, narrowed = narrowed, partialRun = partialRun, subset = subset)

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
        assertEquals(0, RatchetDecision.decide(baseline, subset, maxDrop = null).decision.exitCode)
    }

    @Test
    fun `max-drop over a sampled, subset or partial run is 6 whichever side it is on`() {
        val full = entry("b", "a" to killed, "b" to killed)
        for (odd in listOf(entry("c", "a" to killed, sampled = true), entry("c", "a" to killed, subset = true))) {
            val out = RatchetDecision.decide(full, odd, maxDrop = 5.0)
            assertEquals(6, out.decision.exitCode, out.decision.reason)
            assertTrue(out.decision.reason.contains("max-drop") || out.decision.reason.contains("score"), out.decision.reason)
        }
        val sampledBaseline = entry("b", "a" to killed, "b" to killed, sampled = true)
        assertEquals(6, RatchetDecision.decide(sampledBaseline, entry("c", "a" to killed, "b" to killed), maxDrop = 5.0).decision.exitCode)
        assertEquals(0, RatchetDecision.decide(sampledBaseline, entry("c", "a" to killed, "b" to killed), maxDrop = null).decision.exitCode)
    }

    @Test
    fun `a narrowed current run is 6`() {
        val out = RatchetDecision.decide(entry("b", "a" to killed), entry("c", "a" to killed, narrowed = true), maxDrop = null)
        assertEquals(6, out.decision.exitCode)
        assertTrue(out.decision.reason.contains("narrowed"), out.decision.reason)
    }

    @Test
    fun `a baseline that was a partial run is 6 when named`() {
        val out = RatchetDecision.decide(entry("b", "a" to killed, partialRun = true), entry("c", "a" to killed), maxDrop = null)
        assertEquals(6, out.decision.exitCode)
        assertTrue(out.decision.reason.contains("partial"), out.decision.reason)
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

    private fun keys(range: IntRange, status: MutantStatus = killed) = range.map { "id:$it" to status }.toTypedArray()

    @Test
    fun `full overlap compares everything and says so`() {
        val out = RatchetDecision.decide(entry("b", *keys(1..4)), entry("c", *keys(1..4)), maxDrop = null)
        assertEquals(0, out.decision.exitCode)
        assertEquals("compared 4 of 4 mutants (0 not comparable)", out.summary)
    }

    @Test
    fun `zero overlap between id and v2 keys is 6`() {
        val out = RatchetDecision.decide(entry("b", "id:1" to killed), entry("c", "v2:f|m|r|h|0" to survived), maxDrop = null)
        assertEquals(6, out.decision.exitCode)
        assertTrue(out.decision.reason.contains("compared 0 of 1"), out.decision.reason)
    }

    @Test
    fun `overlap below the minimum is 6 and exactly the minimum compares`() {
        val baseline = entry("b", *keys(1..10))
        val low = entry("c", *keys(1..4), *keys(11..20))
        assertEquals(6, RatchetDecision.decide(baseline, low, maxDrop = null, minOverlap = 0.5).decision.exitCode)
        val half = entry("c", *keys(1..5), *keys(11..15))
        assertEquals(0, RatchetDecision.decide(baseline, half, maxDrop = null, minOverlap = 0.5).decision.exitCode)
        val fortyPercent = entry("c", *keys(1..4), *keys(11..16))
        assertEquals(6, RatchetDecision.decide(baseline, fortyPercent, maxDrop = null, minOverlap = 0.5).decision.exitCode)
    }

    @Test
    fun `an overlap of 0_4 is 6 under the minimum a ratchet gets without the flag`() {
        val minimum = HeadlessOptions.parse(listOf("--workspace", "w", "--target", "t", "--ratchet", "latest-full")).minOverlap
        val out = RatchetDecision.decide(entry("b", *keys(1..10)), entry("c", *keys(1..4), *keys(11..16)), maxDrop = null, minOverlap = minimum)
        assertEquals(6, out.decision.exitCode)
    }

    @Test
    fun `ignored mutants on either side do not change the counts or the overlap`() {
        val ignored = MutantStatus.Ignored
        val baseline = entry("b", *keys(1..4), "id:9" to ignored, "id:10" to killed)
        val current = entry("c", *keys(1..4), "id:9" to killed, "id:10" to ignored, "id:11" to ignored)
        val out = RatchetDecision.decide(baseline, current, maxDrop = null, minOverlap = 0.8)
        assertEquals(0, out.decision.exitCode, out.decision.reason)
        assertEquals("compared 4 of 5 mutants (1 not comparable)", out.summary)
    }

    @Test
    fun `unstable keys are excluded and counted as not comparable`() {
        val unstable = "v2:at:f:1:1|m|r"
        val out = RatchetDecision.decide(entry("b", "v2:a|0" to killed, unstable to killed), entry("c", "v2:a|0" to killed, unstable to survived), maxDrop = null)
        assertEquals(0, out.decision.exitCode)
        assertEquals("compared 1 of 2 mutants (1 not comparable)", out.summary)
    }

    @Test
    fun `a diff run sharing no keys with the baseline is 6`() {
        val out = RatchetDecision.decide(entry("b", *keys(1..3)), entry("c", *keys(7..8), sampled = true), maxDrop = null)
        assertEquals(6, out.decision.exitCode)
    }

    @Test
    fun `a narrowed baseline is 6`() {
        val out = RatchetDecision.decide(entry("b", *keys(1..3), narrowed = true), entry("c", *keys(1..3)), maxDrop = null)
        assertEquals(6, out.decision.exitCode)
        assertTrue(out.decision.reason.contains("narrowed"), out.decision.reason)
    }

    @Test
    fun `a baseline for a different target is 6`() {
        val out = RatchetDecision.decide(entry("b", *keys(1..3), target = "other"), entry("c", *keys(1..3)), maxDrop = null)
        assertEquals(6, out.decision.exitCode)
        assertTrue(out.decision.reason.contains("target"), out.decision.reason)
    }

    @Test
    fun `an empty baseline is 6`() {
        val out = RatchetDecision.decide(entry("b"), entry("c", *keys(1..3)), maxDrop = null)
        assertEquals(6, out.decision.exitCode)
        assertTrue(out.decision.reason.contains("no mutants"), out.decision.reason)
    }

    private fun ratchet(from: MutantStatus, to: MutantStatus) =
        RatchetDecision.decide(entry("b", "id:1" to from, "id:2" to killed), entry("c", "id:1" to to, "id:2" to killed), maxDrop = null)

    @Test
    fun `a score drop equal to the maximum passes and one over it is 5`() {
        val baseline = entry("b", "id:1" to killed, "id:2" to killed, "id:3" to killed, "id:4" to MutantStatus.Timeout)
        val current = entry("c", "id:1" to killed, "id:2" to killed, "id:3" to killed, "id:4" to MutantStatus.Timeout, "id:5" to MutantStatus.NoCoverage)
        // Whole-run score 100 -> 80 with the extra undetected mutant: a drop of 20.
        assertEquals(0, RatchetDecision.decide(baseline, current, maxDrop = 20.0).decision.exitCode)
        assertEquals(5, RatchetDecision.decide(baseline, current, maxDrop = 19.99).decision.exitCode)
    }

    @Test
    fun `max-drop compares whole-run scores including mutants held by one run only`() {
        val baseline = entry("b", "id:1" to killed, "id:2" to killed)
        val current = entry("c", "id:1" to killed, "id:2" to killed, "id:3" to MutantStatus.NoCoverage, "id:4" to MutantStatus.NoCoverage)
        assertEquals(5, RatchetDecision.decide(baseline, current, maxDrop = 10.0, minOverlap = 0.5).decision.exitCode)
        assertEquals(0, RatchetDecision.decide(baseline, current, maxDrop = 50.0, minOverlap = 0.5).decision.exitCode)
    }

    @Test
    fun `new survivors at zero, at the limit and over it`() {
        val baseline = entry("b", *keys(1..4))
        val none = entry("c", *keys(1..4), "id:5" to killed)
        assertEquals(0, RatchetDecision.decide(baseline, none, maxDrop = null, maxNewSurvivors = 0).decision.exitCode)
        assertTrue(RatchetDecision.decide(baseline, none, maxDrop = null).newSurvivors.isEmpty())
        val two = entry("c", *keys(1..4), "id:5" to survived, "id:6" to survived)
        val atLimit = RatchetDecision.decide(baseline, two, maxDrop = null, maxNewSurvivors = 2)
        assertEquals(0, atLimit.decision.exitCode)
        assertEquals(listOf("id:5", "id:6"), atLimit.newSurvivors)
        val over = RatchetDecision.decide(baseline, two, maxDrop = null, maxNewSurvivors = 1)
        assertEquals(5, over.decision.exitCode)
        assertTrue(over.decision.reason.contains("2 new mutants survived (not in baseline)"), over.decision.reason)
        assertEquals(0, RatchetDecision.decide(baseline, two, maxDrop = null).decision.exitCode)
    }

    @Test
    fun `a Killed mutant is a regression only when it ends undetected`() {
        assertEquals(5, ratchet(killed, survived).decision.exitCode)
        assertEquals(5, ratchet(killed, MutantStatus.NoCoverage).decision.exitCode)
        for (status in listOf(MutantStatus.Timeout, MutantStatus.CompileError, MutantStatus.RuntimeError, MutantStatus.Ignored)) {
            assertEquals(0, ratchet(killed, status).decision.exitCode, "Killed to $status")
        }
    }

    @Test
    fun `a Timeout that now survives is newly survived`() {
        val out = ratchet(MutantStatus.Timeout, survived)
        assertEquals(5, out.decision.exitCode)
        assertEquals(listOf("id:1"), out.newlySurvived)
    }

    private val twoNew = entry("b", "id:1" to killed, "id:2" to killed) to entry("c", "id:1" to survived, "id:2" to survived)

    @Test
    fun `only the keys that survive again on the re-run fail the ratchet`() {
        val asked = mutableListOf<List<String>>()
        val out = RatchetDecision.decide(twoNew.first, twoNew.second, maxDrop = null) { keys ->
            asked += keys
            Confirmation(listOf("id:2"))
        }
        assertEquals(listOf(listOf("id:1", "id:2")), asked)
        assertEquals(5, out.decision.exitCode)
        assertEquals(listOf("id:2"), out.newlySurvived)
        assertTrue(out.warnings.single().contains("id:1") && out.warnings.single().contains("did not reproduce"), out.warnings.toString())
    }

    @Test
    fun `when every re-run is killed the ratchet passes with a warning each`() {
        val out = RatchetDecision.decide(twoNew.first, twoNew.second, maxDrop = null) { Confirmation(emptyList(), listOf("re-run of id:1 timed out")) }
        assertEquals(0, out.decision.exitCode)
        assertTrue(out.newlySurvived.isEmpty())
        assertEquals(3, out.warnings.size, out.warnings.toString())
        assertTrue(out.warnings.any { it.contains("timed out") })
        assertEquals(2, out.warnings.count { it.contains("did not reproduce") })
    }

    @Test
    fun `a confirmation is not asked for when nothing newly survived`() {
        val same = entry("b", "id:1" to killed)
        val out = RatchetDecision.decide(same, entry("c", "id:1" to killed), maxDrop = null) { error("must not re-run") }
        assertEquals(0, out.decision.exitCode)
    }

    @Test
    fun `a confirmation's own warnings are kept when the regression stands`() {
        val out = RatchetDecision.decide(twoNew.first, twoNew.second, maxDrop = null) { Confirmation(it, listOf("not re-run")) }
        assertEquals(5, out.decision.exitCode)
        assertEquals(listOf("not re-run"), out.warnings)
    }

    @Test
    fun `a confirm cap re-runs the first keys and leaves the rest as regressions`() {
        val (run, over) = ConfirmCap.split(listOf("a", "b", "c"), max = 2)
        assertEquals(listOf("a", "b"), run)
        assertEquals(listOf("c"), over)
        assertEquals(emptyList<String>(), ConfirmCap.split(listOf("a")).second)
        assertTrue("1 newly survived mutants were not re-run" in ConfirmCap.warning(1))
    }
}
