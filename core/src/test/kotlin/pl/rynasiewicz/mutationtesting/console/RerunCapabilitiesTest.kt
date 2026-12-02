package pl.rynasiewicz.mutationtesting.console

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.AuditRun
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.SurvivorList
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.SurvivorRow
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.SurvivorRun

class RerunCapabilitiesTest {
    private val declared = listOf(Capability.MUTANT_TARGET, Capability.STABLE_IDS, Capability.FILE_TARGET)
    private val withoutVariable = Adapter(run = listOf("a", "\${target}"), capabilities = declared)
    private val withVariable = Adapter(run = listOf("a", "\${mutants}"), capabilities = declared)

    @Test
    fun `mutantTarget without the mutants variable is a single-mutant rerun but not a by-ids one`() {
        val caps = RerunCapabilities.of(withoutVariable)
        assertTrue(caps.singleMutant)
        assertFalse(caps.mutantIds)
        assertFalse(caps.byIds)
    }

    @Test
    fun `the mutants variable in every run argv adds ids`() {
        val caps = RerunCapabilities.of(withVariable)
        assertTrue(caps.singleMutant && caps.mutantIds && caps.byIds)
        assertFalse(RerunCapabilities.of(Adapter(run = listOf("a", "\$\${mutants}"), capabilities = declared)).mutantIds)
    }

    @Test
    fun `no mutantTarget means neither rule`() {
        val caps = RerunCapabilities.of(Adapter(run = listOf("a", "\${mutants}"), capabilities = listOf(Capability.FILE_TARGET)))
        assertFalse(caps.singleMutant || caps.mutantIds)
        assertTrue(caps.fileTarget)
        assertFalse(RerunCapabilities.of(null).singleMutant)
    }

    private fun tests() = listOf("t/a_test.dart")

    private fun rerunMutant(caps: RerunCapabilities) =
        RerunPlan.ofMutant(MutantStatus.Survived, "m1", "lib/a.dart", "a", tests(), caps, unsavedBuffer = false) { true }

    @Test
    fun `an adapter with mutantTarget and no mutants variable, as every bundled descriptor, still reruns one mutant`() {
        assertTrue(rerunMutant(RerunCapabilities.of(withoutVariable)) is RerunPlan.Mutant)
        assertTrue(rerunMutant(RerunCapabilities.of(Adapter(run = listOf("a"), capabilities = listOf(Capability.FILE_TARGET)))) is RerunPlan.Files)
    }

    private fun survivors(caps: RerunCapabilities): SurvivorRun.Plan {
        val row = SurvivorRow("lib/a.dart", "lib/a.dart", "5", 1, 1, "M", "a", "b", noCoverage = false, reason = null)
        return SurvivorRun.plan(SurvivorList(null, "run r1", null, listOf(row)), null, false, caps, RunSettings(workspace = "w", target = "lib/a.dart"))
    }

    @Test
    fun `Run Survivors passes ids only with the mutants variable, and falls back to the file without it`() {
        assertEquals("5", survivors(RerunCapabilities.of(withVariable)).settings?.mutants)
        val fileLevel = survivors(RerunCapabilities.of(withoutVariable)).settings!!
        assertEquals(null, fileLevel.mutants)
        assertEquals("lib/a.dart", fileLevel.target)
    }

    @Test
    fun `audit is supported with audit and ignores, whatever the rerun capabilities`() {
        assertTrue(AuditRun.supported(setOf(Capability.AUDIT, Capability.IGNORES)))
        assertFalse(AuditRun.supported(setOf(Capability.AUDIT, Capability.MUTANT_TARGET)))
        assertFalse(AuditRun.supported(setOf(Capability.IGNORES, Capability.MUTANT_TARGET)))
    }
}
