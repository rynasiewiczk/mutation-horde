package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.console.MutantUrl
import pl.rynasiewicz.mutationtesting.console.RelatedTests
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
}
