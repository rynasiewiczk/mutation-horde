package pl.rynasiewicz.mutationtesting.report

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.controller.AdapterEvent
import pl.rynasiewicz.mutationtesting.controller.FileMutant
import pl.rynasiewicz.mutationtesting.controller.MutantResult
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import java.nio.file.Path

class MutationReportTest {
    private fun text(name: String) = javaClass.getResource("/reports/$name")!!.readText()

    @Test
    fun `schemaVersion 1 and 2 reports load into the same model`() {
        val v1 = MutationReport.read(text("no-coverage-free.json"))
        val v2 = MutationReport.read(text("every-status.json"))
        assertEquals("1", v1.schemaVersion)
        assertEquals("2", v2.schemaVersion)
        assertEquals(MutantStatus.Killed, v1.mutants.first().mutant.status)
        assertEquals(MutantStatus.Killed, v2.mutants.first().mutant.status)
    }

    @Test
    fun `optional fields survive the round trip`() {
        val original = ConfigJson.read(text("every-status.json"))
        val back = MutationReport.read(original).toJson()
        assertEquals(original, back)
        val mutant = back["files"]["lib/a.dart"]["mutants"][0]
        listOf("statusReason", "coveredBy", "killedBy", "description").forEach { assertEquals(original["files"]["lib/a.dart"]["mutants"][0][it], mutant[it], it) }
        assertEquals(original["testFiles"], back["testFiles"])
    }

    @Test
    fun `a report failing validation is rejected`() {
        assertThrows(ReportRejected::class.java) { MutationReport.read("""{"schemaVersion":"2","files":{}}""") }
    }
}

class ReportPathsTest {
    @TempDir
    lateinit var root: Path

    @Test
    fun `reportRoot is joined with the slash key inside the workspace`() {
        assertEquals(root.toAbsolutePath().resolve("pkg").resolve("lib").resolve("a.dart").normalize(), ReportPaths(root, "pkg").resolve("lib/a.dart"))
        assertEquals(root.toAbsolutePath().resolve("lib").resolve("a.dart").normalize(), ReportPaths(root, null).resolve("lib/a.dart"))
    }

    @Test
    fun `a key escaping the workspace is rejected`() {
        assertThrows(PathEscapesWorkspace::class.java) { ReportPaths(root, null).resolve("../outside.dart") }
        assertThrows(PathEscapesWorkspace::class.java) { ReportPaths(root, "pkg").resolve("../../outside.dart") }
    }

    @Test
    fun `a key going up but staying inside resolves`() {
        assertEquals(root.toAbsolutePath().resolve("lib").resolve("a.dart").normalize(), ReportPaths(root, "pkg").resolve("../lib/a.dart"))
    }
}

class ReconcilerTest {
    private fun fm(id: String, status: String, line: Int = 1) = FileMutant(ProtocolFixtures.FILE, MutantResult.fromJson(ProtocolFixtures.mutant(id, line, status)))
    private fun tested(id: String, status: String, line: Int = 1) = AdapterEvent.MutantTested(fm(id, status, line))
    private fun report(vararg mutants: Pair<String, String>) =
        MutationReport.read(ProtocolFixtures.report("2", *mutants.mapIndexed { i, (id, s) -> ProtocolFixtures.mutant(id, i + 1, s) }.toTypedArray()))

    @Test
    fun `the report replaces events by id and wins a status disagreement`() {
        val run = Reconciler.reconcile(listOf(tested("1", "Survived")), report("1" to "Killed"), sampled = false)
        assertEquals(MutantStatus.Killed, run.mutants.single().mutant.mutant.status)
        assertEquals(1, run.changed)
    }

    @Test
    fun `lost and added mutants are kept, and the mismatch count adds them up`() {
        val events = listOf(tested("1", "Survived"), tested("9", "Killed", 3))
        val run = Reconciler.reconcile(events, report("1" to "Killed", "2" to "Survived"), sampled = false)
        assertEquals(1, run.lost)
        assertEquals(1, run.added)
        assertEquals(1, run.changed)
        assertEquals(3, run.mismatches)
        assertEquals(MutantState.LOST, run.mutants.single { it.mutant.mutant.id == "9" }.state)
        assertEquals(setOf("1", "2", "9"), run.mutants.map { it.mutant.mutant.id }.toSet())
    }

    @Test
    fun `lost mutants are not scored`() {
        val run = Reconciler.reconcile(listOf(tested("9", "Survived", 3)), report("1" to "Killed"), sampled = false)
        assertEquals(100.0, run.metrics!!.mutationScore)
    }

    @Test
    fun `a run without runFinished is partial, unscored, and its unfinished mutants are not Survived`() {
        val plan = AdapterEvent.PlanReady(listOf(fm("1", "Pending"), fm("2", "Pending", 2)))
        val run = Reconciler.reconcile(listOf(plan, tested("1", "Killed"), AdapterEvent.MutantStarted("2")), null, sampled = false)
        assertEquals(true, run.partial)
        assertEquals(null, run.metrics)
        assertEquals(MutantState.PARTIAL, run.mutants.single { it.mutant.mutant.id == "1" }.state)
        val unfinished = run.mutants.single { it.mutant.mutant.id == "2" }
        assertEquals(MutantState.UNFINISHED, unfinished.state)
        assertEquals(MutantStatus.Pending, unfinished.mutant.mutant.status)
    }

    @Test
    fun `a basic-tier run with no events reports no mismatches`() {
        assertEquals(0, Reconciler.reconcile(emptyList(), report("1" to "Killed"), sampled = false).mismatches)
    }
}
