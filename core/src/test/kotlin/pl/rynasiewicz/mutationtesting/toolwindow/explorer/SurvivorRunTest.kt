package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.console.RerunCapabilities
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings

class SurvivorRunTest {
    private fun row(id: String, file: String = "lib/a.dart", noCoverage: Boolean = false) =
        SurvivorRow(file, file, id, 1, 1, "M", "a", "b", noCoverage, null)

    private val byIds = setOf(Capability.MUTANT_TARGET, Capability.STABLE_IDS, Capability.FILE_TARGET)
    private val base = RunSettings(workspace = "ws", target = "lib", sample = 20)
    private fun list(vararg rows: SurvivorRow) = SurvivorList(null, "run r1", if (rows.isEmpty()) ExplorerSurvivors.NO_SURVIVORS else null, rows.toList())

    private fun plan(
        list: SurvivorList = list(row("1"), row("2", noCoverage = true)),
        runReason: String? = null,
        stale: Boolean = false,
        capabilities: Set<Capability> = byIds,
        settings: RunSettings? = base,
        exists: (String) -> Boolean = { true },
    ) = SurvivorRun.plan(list, runReason, stale, RerunCapabilities.of(capabilities), settings, exists)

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
        assertTrue(ExplorerSurvivors.NO_RUN in p.disabledReason.orEmpty(), p.disabledReason)
    }

    @Test
    fun `zero survivors disables`() {
        val p = plan(list())
        assertNull(p.settings)
        assertTrue(ExplorerSurvivors.NO_SURVIVORS in p.disabledReason.orEmpty(), p.disabledReason)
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
        assertTrue("the target is outdated, so some survivors may no longer exist" in p.description, p.description)
        assertFalse("outdated" in plan().description, plan().description)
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

    @Test
    fun `a survivor in a deleted file is skipped by id and named in the tooltip`() {
        val p = plan(list(row("1", "lib/gone.dart"), row("2", "lib/a.dart")), exists = { it != "lib/gone.dart" })
        assertEquals("2", p.settings?.mutants)
        assertTrue("file deleted: lib/gone.dart" in p.description, p.description)
    }

    @Test
    fun `a survivor in a deleted file is skipped by the file fallback`() {
        val p = plan(
            list(row("1", "lib/gone.dart"), row("2", "lib/a.dart")),
            capabilities = setOf(Capability.FILE_TARGET),
            exists = { it != "lib/gone.dart" },
        )
        assertEquals("lib/a.dart", p.settings?.target)
        assertTrue("file deleted: lib/gone.dart" in p.description, p.description)
    }

    @Test
    fun `every survivor's file deleted disables`() {
        val p = plan(exists = { false })
        assertNull(p.settings)
        assertTrue("deleted" in p.disabledReason.orEmpty(), p.disabledReason)
    }

    @Test
    fun `an id holding the separator is listed as skipped in the tooltip`() {
        val p = plan(list(row("a,b"), row("2")))
        assertTrue("skipped, name contains ',': a,b" in p.description, p.description)
    }

    @Test
    fun `the file fallback tooltip counts files with all their mutants`() {
        val p = plan(list(row("1", "lib/a.dart"), row("2", "lib/b.dart"), row("3", "lib/a.dart")), capabilities = setOf(Capability.FILE_TARGET))
        assertTrue("2 files (all their mutants)" in p.description, p.description)
    }

    @Test
    fun `a sampled base run stays enabled and says so`() {
        val l = SurvivorList(HistoryEntry(runId = "r1", sampled = true), "run r1", null, listOf(row("1")))
        val p = plan(l)
        assertTrue(p.settings != null)
        assertTrue("sampled" in p.description, p.description)
    }

    @Test
    fun `a base run with restricted tests stays enabled and says so`() {
        val l = SurvivorList(HistoryEntry(runId = "r1", testsRestricted = true), "run r1", null, listOf(row("1")))
        val p = plan(l)
        assertTrue(p.settings != null)
        assertTrue("selection of tests" in p.description, p.description)
        assertFalse("selection of tests" in plan().description, plan().description)
    }
}
