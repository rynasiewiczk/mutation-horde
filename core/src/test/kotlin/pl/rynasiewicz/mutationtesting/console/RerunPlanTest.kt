package pl.rynasiewicz.mutationtesting.console

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.controller.FileMutant
import pl.rynasiewicz.mutationtesting.controller.MutantResult
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutantState
import pl.rynasiewicz.mutationtesting.report.ReconciledRun
import pl.rynasiewicz.mutationtesting.report.RunMutant
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings

class RerunPlanTest {
    private val both = setOf(Capability.MUTANT_TARGET, Capability.STABLE_IDS)
    private val files = setOf(Capability.FILE_TARGET)

    private fun mutant(id: String, file: String, status: String, state: MutantState = MutantState.REPORTED) =
        RunMutant(FileMutant(file, MutantResult.fromJson(ProtocolFixtures.mutant(id, 1, status))), state)

    private fun run(vararg mutants: RunMutant, partial: Boolean = false) = ReconciledRun(mutants.toList(), partial, false, 0, 0, 0)

    private val mixed = run(
        mutant("1", "lib/a.dart", "Survived"),
        mutant("2", "lib/a.dart", "NoCoverage"),
        mutant("3", "lib/b.dart", "Killed"),
        mutant("4", "lib/c.dart", "Timeout"),
        mutant("5", "lib/d.dart", "RuntimeError"),
        mutant("6", "lib/e.dart", "CompileError"),
        mutant("7", "lib/f.dart", "Survived"),
    )

    private fun plan(run: ReconciledRun?, capabilities: Set<Capability>, invalid: Boolean = false, exists: (String) -> Boolean = { true }) =
        RerunPlan.of(LastRun(run, invalid), capabilities, exists)

    @Test
    fun `only Survived and NoCoverage are rerun, never Timeout or a statusMap-failed status`() {
        val files = plan(mixed, files) as RerunPlan.Files
        assertEquals(listOf("lib/a.dart", "lib/f.dart"), files.files)
        val ids = plan(mixed, both) as RerunPlan.Mutants
        assertEquals(listOf("1", "2", "7"), ids.ids)
    }

    @Test
    fun `without both mutantTarget and stableIds the distinct files are targeted, each once`() {
        for (caps in listOf(files, files + Capability.MUTANT_TARGET, files + Capability.STABLE_IDS)) {
            assertEquals(listOf("lib/a.dart", "lib/f.dart"), (plan(mixed, caps) as RerunPlan.Files).files)
        }
    }

    @Test
    fun `with both capabilities exactly the undetected ids are passed`() {
        val statuses = listOf("Killed", "Survived", "NoCoverage", "Timeout")
        val mutants = (0 until 6500).map { i -> mutant("m$i", "lib/f${i % 40}.dart", if (i < 1858) statuses[1 + i % 2] else "Killed") }
        val ids = (plan(run(*mutants.toTypedArray()), both) as RerunPlan.Mutants).ids
        assertEquals(1858, ids.size)
        assertEquals(1858, ids.toSet().size)
    }

    @Test
    fun `lost mutants are not results and are not rerun`() {
        val lost = run(mutant("1", "lib/a.dart", "Survived", MutantState.LOST), mutant("2", "lib/b.dart", "Survived"))
        assertEquals(listOf("lib/b.dart"), (plan(lost, files) as RerunPlan.Files).files)
    }

    @Test
    fun `a deleted file is skipped with a message`() {
        val files = plan(mixed, files) { it != "lib/a.dart" } as RerunPlan.Files
        assertEquals(listOf("lib/f.dart"), files.files)
        assertTrue(files.skipped.single().contains("lib/a.dart"))
        val ids = plan(mixed, both) { it != "lib/a.dart" } as RerunPlan.Mutants
        assertEquals(listOf("7"), ids.ids)
        assertTrue(ids.skipped.single().contains("lib/a.dart"))
    }

    @Test
    fun `the action is disabled after a partial, invalid or incomplete run, or with nothing undetected`() {
        assertTrue(plan(run(mutant("1", "lib/a.dart", "Survived"), partial = true), both) is RerunPlan.Disabled)
        assertTrue(plan(mixed, both, invalid = true) is RerunPlan.Disabled)
        assertTrue(plan(null, both) is RerunPlan.Disabled)
        assertTrue(plan(run(mutant("1", "lib/a.dart", "Killed")), both) is RerunPlan.Disabled)
        assertTrue(plan(mixed, files) { false } is RerunPlan.Disabled)
    }

    @Test
    fun `a file rerun is one run whose target is the comma-separated files, marked subset`() {
        val settings = (plan(mixed, files) as RerunPlan.Files).settings(RunSettings(workspace = "app", target = "lib", sample = 5))
        assertEquals(RunSettings(workspace = "app", target = "lib/a.dart,lib/f.dart", subset = true), settings)
    }

    @Test
    fun `a mutant rerun passes the ids through mutants and keeps the target`() {
        val settings = (plan(mixed, both) as RerunPlan.Mutants).settings(RunSettings(workspace = "app", target = "lib", sample = 5))
        assertEquals(RunSettings(workspace = "app", target = "lib", mutants = "1,2,7", subset = true), settings)
    }

    @Test
    fun `without fileTarget or mutant ids the action is disabled`() {
        for (caps in listOf(emptySet(), setOf(Capability.MUTANT_TARGET), setOf(Capability.STABLE_IDS))) {
            assertTrue(plan(mixed, caps) is RerunPlan.Disabled)
        }
    }

    @Test
    fun `a file or id holding the separator is skipped with a message`() {
        val commas = run(mutant("1", "lib/a,b.dart", "Survived"), mutant("2", "lib/c.dart", "Survived"), mutant("x,y", "lib/c.dart", "Survived"))
        val byFile = plan(commas, files) as RerunPlan.Files
        assertEquals(listOf("lib/c.dart"), byFile.files)
        assertTrue(byFile.skipped.single().contains("lib/a,b.dart"))
        val byId = plan(commas, both) as RerunPlan.Mutants
        assertEquals(listOf("1", "2"), byId.ids)
        assertTrue(byId.skipped.single().contains("x,y"))
    }

    @Test
    fun `mutantTarget counts only when every run argv passes mutants`() {
        val caps = listOf(Capability.MUTANT_TARGET, Capability.STABLE_IDS)
        assertEquals(both, RerunPlan.capabilities(Adapter(run = listOf("a", "\${mutants}"), capabilities = caps)))
        assertEquals(setOf(Capability.STABLE_IDS), RerunPlan.capabilities(Adapter(run = listOf("a", "\${target}"), capabilities = caps)))
        assertEquals(setOf(Capability.STABLE_IDS), RerunPlan.capabilities(Adapter(run = listOf("a", "\$\${mutants}"), capabilities = caps)))
    }

    @Test
    fun `a mutantTarget adapter whose argv has no mutants variable still gets the one-mutant plan`() {
        val adapter = Adapter(run = listOf("a", "\${target}"), capabilities = listOf(Capability.MUTANT_TARGET))
        assertTrue(single(capabilities = adapter.capabilities.orEmpty().toSet()) is RerunPlan.Mutant)
    }

    private fun single(
        status: pl.rynasiewicz.mutationtesting.controller.MutantStatus = pl.rynasiewicz.mutationtesting.controller.MutantStatus.Survived,
        capabilities: Set<Capability> = setOf(Capability.MUTANT_TARGET),
        tests: List<String> = listOf("test/a_test.dart"),
        unsaved: Boolean = false,
        exists: (String) -> Boolean = { true },
    ) = RerunPlan.ofMutant(status, "m1", "lib/a.dart", "a + b", tests, capabilities, unsaved, exists = exists)

    @Test
    fun `mutantTarget alone selects the one-mutant plan, with its covering tests and re-run text`() {
        val plan = single(capabilities = setOf(Capability.MUTANT_TARGET)) as RerunPlan.Mutant
        val settings = plan.settings(RunSettings(workspace = "ws", sample = 5))
        assertEquals("lib/a.dart", settings.target)
        assertEquals("test/a_test.dart", settings.tests)
        assertEquals("m1", settings.mutants)
        assertEquals(true, settings.subset)
        assertEquals(null, settings.sample)
        assertEquals("a + b", settings.rerunOriginal)
        assertEquals(emptyList<String>(), settings.rerunFlaky)
    }

    @Test
    fun `without mutantTarget the file plan runs, and without either the action is disabled`() {
        assertEquals(listOf("lib/a.dart"), (single(capabilities = files) as RerunPlan.Files).files)
        assertTrue(single(capabilities = emptySet()) is RerunPlan.Disabled)
    }

    @Test
    fun `only Survived and Timeout are offered`() {
        for (status in pl.rynasiewicz.mutationtesting.controller.MutantStatus.entries) {
            val offered = status == pl.rynasiewicz.mutationtesting.controller.MutantStatus.Survived || status == pl.rynasiewicz.mutationtesting.controller.MutantStatus.Timeout
            assertEquals(offered, single(status = status) !is RerunPlan.Disabled, status.name)
        }
    }

    @Test
    fun `an unsaved buffer, a missing file or no covering test refuses the rerun`() {
        assertTrue((single(unsaved = true) as RerunPlan.Disabled).reason.contains("unsaved"))
        assertTrue(single(exists = { false }) is RerunPlan.Disabled)
        assertTrue(single(tests = emptyList()) is RerunPlan.Disabled)
    }
}
