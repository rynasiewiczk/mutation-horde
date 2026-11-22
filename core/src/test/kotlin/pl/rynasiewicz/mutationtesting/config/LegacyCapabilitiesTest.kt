package pl.rynasiewicz.mutationtesting.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LegacyCapabilitiesTest {
    private fun config(vararg caps: Capability?) = MutationConfig(
        workspaces = listOf(Workspace(name = "app", adapter = Adapter(run = listOf("x"), capabilities = caps.takeIf { it.isNotEmpty() }?.filterNotNull()))),
    )

    private fun caps(c: MutationConfig) = c.workspaces!!.single().adapter!!.capabilities

    @Test
    fun `an older config declaring audit keeps ignores and baselineRuns`() {
        val migrated = caps(LegacyCapabilities.apply(config(Capability.AUDIT, Capability.FILE_TARGET)))!!
        assertEquals(setOf(Capability.AUDIT, Capability.FILE_TARGET, Capability.IGNORES, Capability.BASELINE_RUNS), migrated.toSet())
    }

    @Test
    fun `nothing is added twice, and an adapter without audit is untouched`() {
        val full = config(Capability.AUDIT, Capability.IGNORES, Capability.BASELINE_RUNS)
        assertEquals(caps(full), caps(LegacyCapabilities.apply(full)))
        val plain = config(Capability.FILE_TARGET)
        assertEquals(listOf(Capability.FILE_TARGET), caps(LegacyCapabilities.apply(plain)))
    }
}
