package pl.rynasiewicz.mutationtesting.console

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.console.RerunSelection.Candidate
import pl.rynasiewicz.mutationtesting.console.RerunSelection.ByFiles
import pl.rynasiewicz.mutationtesting.console.RerunSelection.ByIds
import pl.rynasiewicz.mutationtesting.console.RerunSelection.Chosen
import pl.rynasiewicz.mutationtesting.console.RerunSelection.Refusal
import pl.rynasiewicz.mutationtesting.console.RerunSelection.Refused
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings

class RerunSelectionTest {
    private val byIds = RerunCapabilities(setOf(Capability.MUTANT_TARGET, Capability.STABLE_IDS, Capability.FILE_TARGET), idsInArgv = true)
    private val byFiles = RerunCapabilities(setOf(Capability.FILE_TARGET), idsInArgv = true)
    private val candidates = listOf(Candidate("1", "lib/a.dart"), Candidate("2", "lib/b.dart"), Candidate("3", "lib/a.dart"))

    private fun chosen(c: List<Candidate>, caps: RerunCapabilities, exists: (String) -> Boolean = { true }) =
        RerunSelection.of(c, caps, exists) as Chosen

    @Test
    fun `by ids when mutantTarget, stableIds and the mutants variable allow it`() {
        val c = chosen(candidates, byIds)
        assertEquals(RerunPlan.Mutants(listOf("1", "2", "3"), emptyList()), c.plan)
        assertTrue(c is ByIds)
    }

    @Test
    fun `otherwise by the distinct files, each once`() {
        val c = chosen(candidates, byFiles)
        assertEquals(RerunPlan.Files(listOf("lib/a.dart", "lib/b.dart"), emptyList()), c.plan)
        assertTrue(c is ByFiles)
    }

    @Test
    fun `an adapter taking neither ids nor files refuses`() {
        for (caps in listOf(emptySet(), setOf(Capability.MUTANT_TARGET), setOf(Capability.STABLE_IDS))) {
            assertEquals(Refused(Refusal.NO_TARGETING), RerunSelection.of(candidates, RerunCapabilities(caps, idsInArgv = true)) { true }, caps.toString())
        }
    }

    @Test
    fun `a missing file is skipped and counted, by id and by file`() {
        for (caps in listOf(byIds, byFiles)) {
            val c = chosen(candidates, caps) { it != "lib/b.dart" }
            assertEquals(listOf("lib/b.dart"), c.missingFiles)
            assertEquals(if (caps.byIds) listOf("1", "3") else listOf("lib/a.dart"), (c as? ByIds)?.plan?.ids ?: (c as ByFiles).plan.files)
        }
        assertEquals(Refused(Refusal.ALL_DELETED), RerunSelection.of(candidates, byIds) { false })
    }

    @Test
    fun `a name holding the separator is refused, the id when by id and the path when by file`() {
        val ids = chosen(listOf(Candidate("1,2", "lib/a.dart"), Candidate("3", "lib/b.dart")), byIds)
        assertEquals(listOf("1,2"), ids.unsplittable)
        assertEquals(listOf("3"), (ids as ByIds).plan.ids)
        val files = chosen(listOf(Candidate("1", "lib/a,b.dart"), Candidate("2", "lib/c.dart")), byFiles)
        assertEquals(listOf("lib/a,b.dart"), files.unsplittable)
        assertEquals(Refused(Refusal.ALL_UNSPLITTABLE), RerunSelection.of(listOf(Candidate("1,2", "x")), byIds) { true })
    }

    @Test
    fun `no candidates refuses`() {
        assertEquals(Refused(Refusal.NO_CANDIDATES), RerunSelection.of(emptyList(), byIds) { true })
    }

    @Test
    fun `settings on the plan type needs no when over its kinds`() {
        val base = RunSettings(workspace = "w", sample = 3)
        val file = RerunPlan.Files(listOf("a", "b"), emptyList()).settings(base)!!
        assertEquals("a,b", file.target)
        assertEquals(null, file.sample)
        assertTrue(file.subset == true)
        assertEquals("1,2", RerunPlan.Mutants(listOf("1", "2"), emptyList()).settings(base)!!.mutants)
        assertEquals("m", RerunPlan.Mutant("m", "a", "x", listOf("t")).settings(base)!!.mutants)
        assertEquals(null, RerunPlan.Disabled("why").settings(base))
        assertEquals("why", RerunPlan.Disabled("why").disabledReason)
        assertEquals(null, RerunPlan.Files(listOf("a"), emptyList()).disabledReason)
    }
}
