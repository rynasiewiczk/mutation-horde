package pl.rynasiewicz.mutationtesting.integration

import com.intellij.driver.sdk.invokeAction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/** Audit Ignores tests the ignored mutants; its run is no result of the target and no reuse source (ADR 0001, ADR 0003). */
class AuditScenarioTest {
    private val fixtures: Path = Path.of(requireNotNull(System.getProperty("integration.fixtures.dir")) { "integration.fixtures.dir not set" })

    private val maxCall = "mutation-ignore.json:call=Math.max mutators=ArithmeticOperator"
    private val boundary = "mutation-ignore.json:path=src/math.js mutators=EqualityOperator"
    private val loop = "mutation-ignore.json:path=src/math.js mutators=UpdateOperator"
    private val pathRule = "mutation-ignore.json:path=src/ignored.js"

    /** The strongest verdict per ignore id over a stored audit report, as the Explorer judges it (one survivor keeps an ignore needed). */
    private fun verdicts(report: Path): Map<String, String> {
        val strength = listOf("noLongerNeeded", "uncovered", "inconclusive", "stillNeeded")
        return StoredReport(report).mutants().mapNotNull { (_, m) -> m["auditIgnore"]?.asText()?.let { it to m["auditVerdict"].asText() } }
            .groupBy({ it.first }, { it.second }).mapValues { (_, v) -> v.maxBy { strength.indexOf(it) } }
    }

    @Test
    fun `an audit run judges each ignore, changes no result and is no reuse source`() {
        val project = FixtureCopy.of("js-ts", fixtures)
        // Three controller rules to judge: a kept survivor, a boundary the tests do not assert yet, and a loop whose mutant times out.
        Files.writeString(
            project.resolve("mutation-ignore.json"),
            """
            {
              "rules": [
                { "path": "src/ignored.js", "reason": "path rule without mutators" },
                { "call": "Math.max", "mutators": ["ArithmeticOperator"], "reason": "call rule with mutators" },
                { "path": "src/math.js", "mutators": ["EqualityOperator"], "reason": "boundary not asserted" },
                { "path": "src/math.js", "mutators": ["UpdateOperator"], "reason": "loop counter" }
              ]
            }
            """.trimIndent(),
        )
        FixtureCopy.commitAll(project, "audit rules")
        val store = RunStore(project)
        IdeScenario.run("audit", project) {
            completeWizard()
            val explorer = Explorer(this)
            explorer.open()
            explorer.runSrc(store, 1)
            val baseline = store.reportsInOrder().single()
            val baselineId = store.entryOf(baseline)["runId"].asText()
            val rowsBaseline = explorer.allRows()

            // Audit 1: nothing edited, so every verdict is the controller's view of the current tests.
            explorer.audit(store, 2)
            val audit1 = store.reportsInOrder()[1]
            val entry1 = store.entryOf(audit1)
            assertTrue(entry1["audit"].asBoolean(), "the run is recorded as an audit run")
            // Explorer runs always pass the related tests as a selection, so the audit is narrowed and a survivor proves nothing.
            assertEquals(
                mapOf(pathRule to "noLongerNeeded", maxCall to "inconclusive", boundary to "inconclusive", loop to "inconclusive"),
                verdicts(audit1),
                "the path rule's mutants are all killed; a survivor under narrowed tests and the timed-out loop are inconclusive",
            )
            val kept = StoredReport(audit1).mutant("src/math.js", "ArithmeticOperator", 6, "x - 0")
            assertEquals("ignore mutation-ignore.json#1 not proven needed (narrowed tests)", kept["statusReason"].asText())
            assertEquals("Survived", kept["status"].asText(), "an audit keeps the tested status")
            assertEquals(1, entry1["unaudited"].asInt(), "the inline marker on SUM cannot be tested (Stryker skips it)")
            explorer.refreshAndExpand()
            assertEquals(rowsBaseline, explorer.allRows(), "the score shown is the last real run's")

            // An unchanged run after an audit reuses the real run, never the audit.
            explorer.runSrc(store, 3)
            val auditId = entry1["runId"].asText()
            val reused = store.entryOf(store.reportsInOrder()[2])["reused"]
            assertTrue(reused != null && reused.size() > 0, "the unchanged run reuses files: $reused")
            for ((path, file) in reused.properties()) assertEquals(baselineId, file["from"].asText(), "$path is carried from the first real run, not the audit")
            assertFalse(reused.properties().any { it.value["from"].asText() == auditId })

            // Strengthen the tests so the boundary mutant dies, then audit again.
            val test = project.resolve("test/math.test.js")
            Files.writeString(
                test,
                Files.readString(test).replace(
                    "  it('adult boundary is not asserted'",
                    "  it('adult boundary', () => { expect(isAdult(18)).toBe(true); expect(isAdult(17)).toBe(false); });\n  it('adult boundary is not asserted'",
                ),
            )
            invokeAction("Synchronize", now = false)
            explorer.refreshAndExpand()
            // A refresh can show a tree that differs from the baseline before staleness is worked out: wait for Outdated itself.
            IdeScenario.eventually("the changed tests show as Outdated", describe = { "rows: ${explorer.allRows()} baseline: $rowsBaseline" }) { explorer.allRows().any { it.contains("Outdated") } }
            val rowsOutdated = explorer.allRows()
            explorer.audit(store, 4)
            val audit2 = store.reportsInOrder()[3]
            assertEquals(
                mapOf(pathRule to "noLongerNeeded", maxCall to "inconclusive", boundary to "noLongerNeeded", loop to "inconclusive"),
                verdicts(audit2),
                "the boundary ignore is no longer needed once the test asserts it",
            )
            explorer.refreshAndExpand()
            assertEquals(rowsOutdated, explorer.allRows(), "an audit run clears no Outdated state and changes no score")
        }
        FixtureCopy.delete(project)
    }
}
