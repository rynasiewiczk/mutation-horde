package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings

class SurvivorRunTest {
    private fun row(id: String, file: String = "lib/a.dart", noCoverage: Boolean = false) =
        SurvivorRow(file, file, id, 1, 1, "M", "a", "b", noCoverage, null)

    private val byIds = setOf(Capability.MUTANT_TARGET, Capability.STABLE_IDS, Capability.FILE_TARGET)
    private val base = RunSettings(workspace = "ws", target = "lib", sample = 20)
    private fun list(vararg rows: SurvivorRow) = SurvivorList(null, "run r1", if (rows.isEmpty()) "no survivors" else null, rows.toList())

    private fun plan(
        list: SurvivorList = list(row("1"), row("2", noCoverage = true)),
        runReason: String? = null,
        stale: Boolean = false,
        capabilities: Set<Capability> = byIds,
        settings: RunSettings? = base,
    ) = SurvivorRun.plan(list, runReason, stale, capabilities, settings)

    @Test
    fun `survivors run by id as an unsampled subset`() {
        val p = plan()
        val s = requireNotNull(p.settings)
        assertEquals("1,2", s.mutants)
        assertEquals(true, s.subset)
        assertNull(s.sample)
        assertEquals("lib", s.target)
        assertNull(p.disabledReason)
    }

    @Test
    fun `only the pane's undetected rows are run`() {
        assertEquals("7", plan(list(row("7"))).settings?.mutants)
    }

    @Test
    fun `no run disables with the pane's note`() {
        val p = plan(SurvivorList(null, null, ExplorerSurvivors.NO_RUN, emptyList()))
        assertNull(p.settings)
        assertTrue("no run" in p.disabledReason.orEmpty(), p.disabledReason)
    }

    @Test
    fun `zero survivors disables`() {
        val p = plan(list())
        assertNull(p.settings)
        assertTrue("no survivors" in p.disabledReason.orEmpty(), p.disabledReason)
    }

    @Test
    fun `a Run disabled reason disables with that reason`() {
        val p = plan(runReason = "Tick at least one related test to run")
        assertNull(p.settings)
        assertEquals("Tick at least one related test to run", p.disabledReason)
    }

    @Test
    fun `no run settings disables`() {
        assertNull(plan(settings = null).settings)
    }

    @Test
    fun `a stale entry stays enabled and says so`() {
        val p = plan(stale = true)
        assertTrue(p.settings != null)
        assertTrue("stale" in p.description, p.description)
        assertFalse("stale" in plan().description, plan().description)
    }

    @Test
    fun `without targetable stable ids the files are rerun`() {
        val p = plan(list(row("1", "lib/a.dart"), row("2", "lib/b.dart"), row("3", "lib/a.dart")), capabilities = setOf(Capability.FILE_TARGET))
        val s = requireNotNull(p.settings)
        assertEquals("lib/a.dart,lib/b.dart", s.target)
        assertNull(s.mutants)
        assertEquals(true, s.subset)
        assertNull(s.sample)
    }

    @Test
    fun `an adapter taking neither ids nor files disables`() {
        val p = plan(capabilities = emptySet())
        assertNull(p.settings)
        assertTrue("neither" in p.disabledReason.orEmpty(), p.disabledReason)
    }

    @Test
    fun `an id holding the separator is skipped`() {
        assertEquals("2", plan(list(row("a,b"), row("2"))).settings?.mutants)
    }
}
