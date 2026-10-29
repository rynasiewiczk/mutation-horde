package pl.rynasiewicz.mutationtesting.report

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.Display
import pl.rynasiewicz.mutationtesting.config.ReportStatus
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.controller.MutantStatus

class ScoreTest {
    private fun text(name: String) = javaClass.getResource("/reports/$name")!!.readText()

    private fun metrics(name: String) = Metrics.of(MutationReport.read(text("$name.json")).mutants.map { it.mutant.status })

    @ParameterizedTest
    @ValueSource(strings = ["strykerjs-spike", "pit-spike", "every-status", "no-coverage-free", "only-invalid"])
    fun `scores equal mutation-testing-metrics on the golden reports`(name: String) {
        val golden = ConfigJson.read(text("$name.metrics.json"))
        val m = metrics(name)
        fun score(key: String) = golden[key].takeUnless { it.isNull }?.asDouble()
        assertEquals(score("mutationScore"), m.mutationScore)
        assertEquals(score("mutationScoreBasedOnCoveredCode"), m.coveredCodeScore)
        assertEquals(golden["totalDetected"].asInt(), m.detected)
        assertEquals(golden["totalUndetected"].asInt(), m.undetected)
        assertEquals(golden["totalInvalid"].asInt(), m.invalid)
        assertEquals(golden["ignored"].asInt(), m.count(MutantStatus.Ignored))
    }

    @Test
    fun `Timeout counts as detected in both scores`() {
        val m = Metrics.of(listOf(MutantStatus.Timeout, MutantStatus.Survived))
        assertEquals(50.0, m.mutationScore)
        assertEquals(50.0, m.coveredCodeScore)
    }

    @Test
    fun `invalid and ignored mutants are excluded from the score but still counted and shown`() {
        val m = metrics("every-status")
        assertEquals(60.0, m.mutationScore)
        val run = Reconciler.reconcile(emptyList(), MutationReport.read(text("every-status.json")), sampled = false)
        val line = run.summary(Thresholds(80, 60), null).single { it.startsWith("Invalid") }
        assertEquals("Invalid or ignored: 1 compile errors, 1 runtime errors, 1 ignored", line)
    }

    @Test
    fun `only invalid or ignored mutants give no score and no threshold colour`() {
        val m = metrics("only-invalid")
        assertNull(m.mutationScore)
        assertNull(m.coveredCodeScore)
        assertNull(Thresholds(80, 60).level(m.mutationScore))
        val run = Reconciler.reconcile(emptyList(), MutationReport.read(text("only-invalid.json")), sampled = false)
        assertEquals("Mutation score: no score", run.summary(Thresholds(80, 60), null).first())
    }

    @Test
    fun `without NoCoverage the covered-code score is not shown a second time`() {
        assertFalse(metrics("no-coverage-free").showsCoveredCodeScore)
        assertTrue(metrics("every-status").showsCoveredCodeScore)
        val run = Reconciler.reconcile(emptyList(), MutationReport.read(text("no-coverage-free.json")), sampled = false)
        assertTrue(run.summary(Thresholds(80, 60), null).none { it.startsWith("Score on covered code") })
    }

    @Test
    fun `thresholds follow Stryker, boundaries included`() {
        val t = Thresholds(high = 80, low = 60)
        assertEquals(ScoreLevel.HIGH, t.level(80.0))
        assertEquals(ScoreLevel.HIGH, t.level(95.0))
        assertEquals(ScoreLevel.WARNING, t.level(79.99))
        assertEquals(ScoreLevel.WARNING, t.level(60.0))
        assertEquals(ScoreLevel.LOW, t.level(59.99))
    }

    @Test
    fun `the default statusMap maps NoCoverage to failed and every status has a mapping`() {
        val mapping = StatusMapping(null)
        assertEquals(Display.FAILED, mapping.display(ReportStatus.NoCoverage))
        ReportStatus.entries.forEach { mapping.display(it) }
    }

    @Test
    fun `a partial statusMap falls back to the defaults per key`() {
        val mapping = StatusMapping(mapOf(ReportStatus.RuntimeError to Display.FAILED))
        assertEquals(Display.FAILED, mapping.display(ReportStatus.RuntimeError))
        assertEquals(Display.PASSED, mapping.display(ReportStatus.Killed))
        assertEquals(Display.IGNORED, mapping.display(ReportStatus.CompileError))
    }

    @Test
    fun `a statusMap remap changes colours but not the score`() {
        val report = MutationReport.read(text("every-status.json"))
        val remapped = StatusMapping(ReportStatus.entries.associateWith { Display.PASSED })
        assertEquals(Display.PASSED, remapped.display(ReportStatus.Survived))
        val run = Reconciler.reconcile(emptyList(), report, sampled = false)
        assertEquals(60.0, run.metrics!!.mutationScore)
    }

    @Test
    fun `a sampled run is labelled sampled wherever its score is shown`() {
        val run = Reconciler.reconcile(emptyList(), MutationReport.read(text("every-status.json")), sampled = true)
        val lines = run.summary(Thresholds(80, 60), 30).filter { "score" in it.lowercase() }
        assertEquals(2, lines.size)
        assertTrue(lines.all { "sampled, 30 mutants" in it }, lines.toString())
    }
}
