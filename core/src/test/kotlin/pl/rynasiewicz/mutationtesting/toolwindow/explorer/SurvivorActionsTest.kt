package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.console.MutantUrl
import pl.rynasiewicz.mutationtesting.console.RelatedTests
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutationReport

class SurvivorActionsTest {
    private val row = SurvivorRow("lib/a.dart", "lib/a.dart", "2", 2, 5, "ArithmeticOperator", "3", "x", noCoverage = false, reason = null)

    private fun report(): MutationReport {
        val survivor = ProtocolFixtures.mutant("2", 2, "Survived").also { m ->
            m.putArray("coveredBy").add("t1").add("t2")
        }
        val tree = ProtocolFixtures.report("2", ProtocolFixtures.mutant("1", 1, "Killed"), survivor)
        tree.set<ObjectNode>(
            "testFiles",
            ConfigJson.read(
                """{"test/a_test.dart":{"tests":[{"id":"t1","name":"adds","location":{"start":{"line":4,"column":1}}}]},
                    "test/gone_test.dart":{"tests":[{"id":"t2","name":"old"}]}}""",
            ),
        )
        return MutationReport.read(tree)
    }

    @Test
    fun `a row carries the same mutant url as its Run window node`() {
        assertEquals(MutantUrl("lib/a.dart", 2, 5), SurvivorActions.url(row))
        assertEquals("mutant://lib/a.dart:2:5", SurvivorActions.url(row).toString())
    }

    @Test
    fun `Open Test offers what the Run window offers for the same mutant`() {
        val run = SurvivorActions.run(report(), sampled = false)
        val exists = { file: String -> file != "test/gone_test.dart" }
        val tests = SurvivorActions.tests(run, row, exists)
        assertEquals(RelatedTests.of(run, "2", exists), tests)
        assertEquals(listOf("test/a_test.dart"), tests.map { it.file })
        assertEquals(4, tests.single().line)
    }

    @Test
    fun `no related tests disables Open Test`() {
        val run = SurvivorActions.run(report(), sampled = false)
        assertTrue(SurvivorActions.tests(run, row.copy(mutantId = "1"), { true }).isEmpty())
    }

    @Test
    fun `the title counts rows and names the run`() {
        val entry = pl.rynasiewicz.mutationtesting.history.HistoryEntry(
            runId = "r1", target = "lib/a.dart", sampled = false, sampleSize = null, subset = false,
            finishedAtMillis = java.time.Instant.parse("2026-11-05T10:30:00Z").toEpochMilli(),
        )
        val list = SurvivorList(entry, "ignored", null, listOf(row))
        assertEquals("Survivors (1) — Last run: 5 Nov 10:30", SurvivorActions.title(list, java.time.ZoneOffset.UTC, java.time.Instant.parse("2026-11-15T00:00:00Z")))
        assertEquals("Survivors (0)", SurvivorActions.title(SurvivorList(null, null, ExplorerSurvivors.NO_RUN, emptyList())))
    }

    @Test
    fun `rerun is offered for a Survived row only, never a NoCoverage row`() {
        assertTrue(SurvivorActions.rerunOffered(row))
        assertTrue(!SurvivorActions.rerunOffered(row.copy(noCoverage = true)))
        assertTrue(!SurvivorActions.rerunOffered(null))
    }

    @Test
    fun `a rerun plan for a row uses its id, file and original text`() {
        val caps = pl.rynasiewicz.mutationtesting.console.RerunCapabilities.of(setOf(pl.rynasiewicz.mutationtesting.config.Capability.MUTANT_TARGET))
        val plan = SurvivorActions.rerunPlan(row, listOf("test/a_test.dart"), caps, unsavedBuffer = false) { true }
            as pl.rynasiewicz.mutationtesting.console.RerunPlan.Mutant
        val settings = plan.settings(pl.rynasiewicz.mutationtesting.runconfig.RunSettings())
        assertEquals("2", settings.mutants)
        assertEquals("3", settings.rerunOriginal)
        assertTrue(SurvivorActions.rerunPlan(row, listOf("t"), caps, unsavedBuffer = true) { true } is pl.rynasiewicz.mutationtesting.console.RerunPlan.Disabled)
        assertTrue(SurvivorActions.rerunPlan(row.copy(noCoverage = true), listOf("t"), caps, false) { true } is pl.rynasiewicz.mutationtesting.console.RerunPlan.Disabled)
    }

    @Test
    fun `a Killed or Timeout result removes the row and every other result keeps it`() {
        val other = row.copy(mutantId = "9")
        val list = SurvivorList(null, null, null, listOf(row, other))
        assertEquals(listOf(other), SurvivorActions.afterRerun(list, "2", MutantStatus.Killed).rows)
        assertEquals(listOf(other), SurvivorActions.afterRerun(list, "2", MutantStatus.Timeout).rows)
        for (kept in listOf(MutantStatus.Survived, MutantStatus.NoCoverage, MutantStatus.RuntimeError, MutantStatus.CompileError, MutantStatus.Ignored)) {
            assertEquals(list, SurvivorActions.afterRerun(list, "2", kept), kept.name)
        }
    }

    @Test
    fun `a rerun settles only with an answer from a finished run`() {
        val settled = SurvivorActions.RerunReport.Settled(MutantStatus.Killed)
        assertEquals(settled, SurvivorActions.rerunReport(MutantStatus.Killed, unfinished = false, statusReason = null))
        assertEquals(SurvivorActions.RerunReport.Settled(MutantStatus.Timeout), SurvivorActions.rerunReport(MutantStatus.Timeout, false, null))
        assertEquals(SurvivorActions.RerunReport.Settled(MutantStatus.Survived), SurvivorActions.rerunReport(MutantStatus.Survived, false, null))
        assertEquals(SurvivorActions.RerunReport.NoResult, SurvivorActions.rerunReport(null, false, null))
        for (bad in listOf(MutantStatus.RuntimeError, MutantStatus.CompileError, MutantStatus.NoCoverage, MutantStatus.Ignored)) {
            val report = SurvivorActions.rerunReport(bad, false, null) as SurvivorActions.RerunReport.Inconclusive
            assertTrue(report.message.startsWith("Re-run inconclusive:") && report.message.contains(bad.name), report.message)
        }
        // A partial re-run decides nothing, whatever result it carries.
        assertTrue(SurvivorActions.rerunReport(MutantStatus.Killed, unfinished = true, statusReason = null) is SurvivorActions.RerunReport.Inconclusive)
        assertTrue(SurvivorActions.rerunReport(null, unfinished = true, statusReason = null) is SurvivorActions.RerunReport.Inconclusive)
        assertTrue(SurvivorActions.rerunReport(MutantStatus.Killed, false, "killed only by flaky test(s): a") is SurvivorActions.RerunReport.Inconclusive)
    }

    @Test
    fun `a survivor the report links to no test is re-run against the tests its run used`() {
        val entry = pl.rynasiewicz.mutationtesting.history.HistoryEntry(
            tests = mapOf("test/a_test.dart" to pl.rynasiewicz.mutationtesting.controller.UsedTest("h", listOf(row.file)), "test/z_test.dart" to pl.rynasiewicz.mutationtesting.controller.UsedTest("h", listOf("lib/other.dart"))),
        )
        assertEquals(listOf("test/a_test.dart"), SurvivorActions.rerunTests(row, emptyList(), entry))
        assertEquals(listOf("test/named_test.dart"), SurvivorActions.rerunTests(row, listOf("test/named_test.dart"), entry))
        assertEquals(emptyList<String>(), SurvivorActions.rerunTests(row, emptyList(), null))
        val caps = pl.rynasiewicz.mutationtesting.console.RerunCapabilities.of(setOf(pl.rynasiewicz.mutationtesting.config.Capability.MUTANT_TARGET))
        val plan = SurvivorActions.rerunPlan(row, SurvivorActions.rerunTests(row, emptyList(), entry), caps, unsavedBuffer = false) { true }
        assertTrue(plan is pl.rynasiewicz.mutationtesting.console.RerunPlan.Mutant, plan.toString())
    }

    @Test
    fun `a rerun passes the run's flaky tests to the adapter`() {
        val caps = pl.rynasiewicz.mutationtesting.console.RerunCapabilities.of(setOf(pl.rynasiewicz.mutationtesting.config.Capability.MUTANT_TARGET))
        val plan = SurvivorActions.rerunPlan(row, listOf("t"), caps, unsavedBuffer = false, flaky = listOf("t/a_test.dart: x")) { true }
            as pl.rynasiewicz.mutationtesting.console.RerunPlan.Mutant
        assertEquals(listOf("t/a_test.dart: x"), plan.settings(pl.rynasiewicz.mutationtesting.runconfig.RunSettings()).rerunFlaky)
    }

    private val span = pl.rynasiewicz.mutationtesting.controller.Location(
        pl.rynasiewicz.mutationtesting.controller.Position(1, 9),
        pl.rynasiewicz.mutationtesting.controller.Position(1, 14),
    )

    @Test
    fun `the diff splices the replacement into the lines the span covers`() {
        val spanned = row.copy(original = "a + b", replacement = "a - b", rawReplacement = "a - b", location = span)
        val diff = SurvivorActions.diff(spanned, "int x = a + b;\nreturn x;")
        assertEquals(pl.rynasiewicz.mutationtesting.decoration.MutantDiff.Changed(listOf("int x = a + b;"), listOf("int x = a - b;")), diff)
    }

    @Test
    fun `the diff prefers the unflattened replacement over the display one`() {
        val spanned = row.copy(original = "a + b", replacement = "a - b", rawReplacement = "a *\n b", location = span)
        val diff = SurvivorActions.diff(spanned, "int x = a + b;") as pl.rynasiewicz.mutationtesting.decoration.MutantDiff.Changed
        assertEquals(listOf("int x = a *", " b;"), diff.after)
    }

    @Test
    fun `a row without a span or over changed source has no diff`() {
        val changed = pl.rynasiewicz.mutationtesting.decoration.MutantDiff.SourceChanged
        assertEquals(changed, SurvivorActions.diff(row, "int x = a + b;"))
        val spanned = row.copy(original = "a + b", location = span)
        assertEquals(changed, SurvivorActions.diff(spanned, "int x = a * b;"))
    }
}
