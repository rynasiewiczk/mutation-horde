package pl.rynasiewicz.mutationtesting.history

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.AdapterDescription
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.controller.MutantStatus.CompileError
import pl.rynasiewicz.mutationtesting.controller.MutantStatus.Ignored
import pl.rynasiewicz.mutationtesting.controller.MutantStatus.Killed
import pl.rynasiewicz.mutationtesting.controller.MutantStatus.NoCoverage
import pl.rynasiewicz.mutationtesting.controller.MutantStatus.RuntimeError
import pl.rynasiewicz.mutationtesting.controller.MutantStatus.Survived
import pl.rynasiewicz.mutationtesting.controller.MutantStatus.Timeout
import pl.rynasiewicz.mutationtesting.controller.RunFingerprint

class BaselineRulesTest {
    private fun entry(
        id: String,
        at: Long,
        statuses: Map<String, MutantStatus> = mapOf("a" to Killed),
        adapter: String? = "1.0.0",
        tool: String? = "5.0",
        stable: Boolean = true,
        sampled: Boolean = false,
        target: String = "lib",
    ) = HistoryEntry(
        runId = id, finishedAtMillis = at, target = target, stableIds = stable, sampled = sampled, statuses = statuses,
        fingerprint = RunFingerprint(
            buildMap {
                adapter?.let { put(AdapterDescription.ADAPTER_VERSION, it) }
                tool?.let { put(AdapterDescription.TOOL_VERSION, it) }
            },
        ),
    )

    private fun find(vararg entries: HistoryEntry, skipped: List<SkippedRow> = emptyList()) =
        RunDelta.find(entries.sortedByDescending { it.finishedAtMillis }, skipped, entries.maxBy { it.finishedAtMillis })

    // --- reset boundary
    @Test
    fun `a minor bump of a stableIds adapter keeps the delta but refuses reuse`() {
        val old = entry("1", 1, adapter = "1.0.0")
        val new = entry("2", 2, adapter = "1.1.0")
        assertNull(BaselineRules.resetReason(old, new))
        assertTrue(BaselineRules.reuseRefused(old, new))
        assertTrue(find(new, old) is DeltaOutcome.Found)
    }

    @Test
    fun `a major bump of a stableIds adapter resets`() {
        assertEquals("adapter 1.0.0 → 2.0.0", BaselineRules.resetReason(entry("1", 1), entry("2", 2, adapter = "2.0.0")))
        assertEquals(DeltaOutcome.Reset("adapter 1.0.0 → 2.0.0"), find(entry("2", 2, adapter = "2.0.0"), entry("1", 1)))
    }

    @Test
    fun `any version change of an adapter without stableIds resets`() {
        assertEquals("adapter 1.0.0 → 1.0.1", BaselineRules.resetReason(entry("1", 1, stable = false), entry("2", 2, adapter = "1.0.1", stable = false)))
    }

    @Test
    fun `a tool version change resets and refuses reuse`() {
        val old = entry("1", 1)
        val new = entry("2", 2, tool = "5.1")
        assertEquals("tool 5.0 → 5.1", BaselineRules.resetReason(old, new))
        assertTrue(BaselineRules.reuseRefused(old, new))
    }

    @Test
    fun `no version change neither resets nor refuses reuse`() {
        assertNull(BaselineRules.resetReason(entry("1", 1), entry("2", 2)))
        assertFalse(BaselineRules.reuseRefused(entry("1", 1), entry("2", 2)))
    }

    // --- sampled rows
    @Test
    fun `the search skips sampled rows to the older full row, sampled then sampled included`() {
        val full = entry("1", 1)
        val outcome = find(entry("4", 4), entry("3", 3, sampled = true), entry("2", 2, sampled = true), full) as DeltaOutcome.Found
        assertEquals(full, outcome.older)
    }

    @Test
    fun `a sampled run may be the newer run and gives an overlap delta`() {
        val outcome = find(entry("2", 2, mapOf("a" to Survived), sampled = true), entry("1", 1)) as DeltaOutcome.Found
        assertTrue(outcome.delta!!.overlapOnly)
        assertEquals(setOf("a"), outcome.delta!!.newlySurvivedKeys)
    }

    @Test
    fun `only sampled older rows leave no baseline`() {
        assertEquals(DeltaOutcome.NoBaseline, find(entry("2", 2), entry("1", 1, sampled = true)))
    }

    @Test
    fun `sample arguments are detected in every spelling`() {
        assertTrue(BaselineRules.sampledByArgs(listOf("run", "--sample", "20")))
        assertTrue(BaselineRules.sampledByArgs(listOf("run", "--sample=20")))
        assertTrue(BaselineRules.sampledByArgs(listOf("run", "--sample", "\${sample}")))
        assertFalse(BaselineRules.sampledByArgs(listOf("run", "--sampler")))
    }

    // --- discarded / unreadable rows
    @Test
    fun `a skipped row between the runs gives a fresh baseline, never a fallback to an older row`() {
        val skipped = listOf(SkippedRow(SkippedRow.Kind.UNMIGRATABLE, 2, "discarded"))
        assertEquals(DeltaOutcome.FreshBaseline, find(entry("3", 3), entry("1", 1), skipped = skipped))
    }

    @Test
    fun `a skipped row older than the nearest candidate does not block`() {
        val skipped = listOf(SkippedRow(SkippedRow.Kind.CORRUPT, 1, "corrupt"))
        assertTrue(find(entry("3", 3), entry("2", 2), skipped = skipped) is DeltaOutcome.Found)
    }

    @Test
    fun `the skip over sampled rows stops at a discarded row`() {
        val skipped = listOf(SkippedRow(SkippedRow.Kind.NEWER_PLUGIN, 3, "newer"))
        assertEquals(DeltaOutcome.FreshBaseline, find(entry("4", 4), entry("2", 2, sampled = true), entry("1", 1), skipped = skipped))
    }

    // --- status pairs
    private fun change(before: MutantStatus, after: MutantStatus) =
        (find(entry("2", 2, mapOf("a" to after)), entry("1", 1, mapOf("a" to before))) as DeltaOutcome.Found).delta!!

    @Test
    fun `Killed and Timeout to Survived or NoCoverage count as newly survived`() {
        for (before in listOf(Killed, Timeout)) for (after in listOf(Survived, NoCoverage)) {
            assertEquals(setOf("a"), change(before, after).newlySurvivedKeys, "$before -> $after")
        }
    }

    @Test
    fun `the mirror pairs count as newly killed`() {
        for (before in listOf(Survived, NoCoverage)) for (after in listOf(Killed, Timeout)) {
            assertEquals(setOf("a"), change(before, after).newlyKilledKeys, "$before -> $after")
        }
    }

    @Test
    fun `CompileError RuntimeError and Ignored on either side never count`() {
        for (other in listOf(CompileError, RuntimeError, Ignored)) for (counted in listOf(Killed, Survived)) {
            for ((b, a) in listOf(counted to other, other to counted)) {
                val d = change(b, a)
                assertTrue(d.newlySurvivedKeys.isEmpty() && d.newlyKilledKeys.isEmpty(), "$b -> $a")
            }
        }
    }

    @Test
    fun `a key present in only one run is not counted`() {
        val d = (find(entry("2", 2, mapOf("b" to Survived)), entry("1", 1, mapOf("a" to Killed))) as DeltaOutcome.Found).delta!!
        assertTrue(d.newlySurvivedKeys.isEmpty())
    }
}

class SampledRunTest {
    @Test
    fun `a raw sample argument gives its count and a placeholder gives none`() {
        assertEquals(20, BaselineRules.sampleFromArgv(listOf("run", "--sample", "20")))
        assertEquals(20, BaselineRules.sampleFromArgv(listOf("run", "--sample=20")))
        assertNull(BaselineRules.sampleFromArgv(listOf("run", "--sample", "\${sample}")))
        assertNull(BaselineRules.sampleFromArgv(null))
    }

    @Test
    fun `a sampled run reads as sampled with its per-file or total size`() {
        val raw = HistoryEntry(sampled = true, sampleSize = 20, fingerprint = RunFingerprint(mapOf("run.argv" to """["dart","--sample","20"]""")))
        assertEquals("sampled (20/file)", raw.sampleText)
        assertEquals("sampled, 30 mutants", HistoryEntry(sampled = true, sampleSize = 30).sampleText)
        assertEquals("", HistoryEntry().sampleText)
    }
}
