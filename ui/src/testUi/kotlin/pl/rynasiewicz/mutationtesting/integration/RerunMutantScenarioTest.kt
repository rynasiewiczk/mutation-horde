package pl.rynasiewicz.mutationtesting.integration

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/**
 * "Re-run this mutant" in the Survivors pane tests the survivor (its whole file for StrykerJS, which has no mutantTarget)
 * and stores its result as a subset run beside the full run, which it leaves as it was (CONTEXT.md, Re-run this mutant).
 */
class RerunMutantScenarioTest {
    private val fixtures: Path = Path.of(requireNotNull(System.getProperty("integration.fixtures.dir")) { "integration.fixtures.dir not set" })
    private val rerun = "Re-run this mutant"

    @Test
    fun `re-run tests the survivor, refuses a mutant no test reached and stores a subset run`() {
        val project = FixtureCopy.of("js-ts", fixtures)
        val store = RunStore(project)
        IdeScenario.run("rerunmutant", project) {
            completeWizard()
            val explorer = Explorer(this)
            explorer.open()
            explorer.runSrc(store, 1)
            FixtureCopy.commitAll(project)
            val stored = store.snapshot()
            val fullRun = store.reportsInOrder().single()
            val rowsBefore = explorer.allRows()
            val survivors = Survivors(this)

            // A mutant no test reached has nothing to rerun against: the entry is not offered.
            explorer.select("uncovered.js")
            IdeScenario.eventually("the survivors of uncovered.js", describe = { "items: ${survivors.items()}" }) { survivors.items().let { it.isNotEmpty() && it.all { i -> i.startsWith("uncovered.js") } } }
            survivors.select("line 2")
            val refused = survivors.menu()
            survivors.closeMenu()
            assertTrue(refused.isNotEmpty(), "the menu opened on the selected mutant (a positive control): $refused")
            assertNotEquals(true, refused[rerun], "$rerun is not offered on a NoCoverage mutant: $refused")

            // A survivor: offered, and the rerun tests that one mutant.
            val before = RunConsole.summary(this)
            survivors.perform(rerun) {
                explorer.select("math.js")
                IdeScenario.eventually("the survivors of math.js only", describe = { "items: ${survivors.items()}" }) { survivors.items().let { i -> i.isNotEmpty() && i.all { it.startsWith("math.js") } } }
                survivors.select("line 10 · Replaced age >= 18 with true")
            }
            // StrykerJS declares fileTarget but not mutantTarget, so the rerun tests the survivor's whole file (RerunPlan.ofMutant):
            // its undetected mutants fail, the rest pass. A streaming summary is partial, so wait for the final count.
            val undetected = StoredReport(fullRun).mutants().count { (file, m) -> file == "src/math.js" && m["status"].asText() in setOf("Survived", "NoCoverage") }
            IdeScenario.eventually("the rerun's final result in the Run window", 180.seconds, describe = { "summary: ${RunConsole.summary(this)} (before: $before, expected $undetected failed)" }) {
                RunConsole.summary(this)?.substringBefore(",") == "$undetected tests failed"
            }
            // The summary is final before the run ends: the controller stores the result after the adapter exits, and only
            // then does the run's process end. Asserting at the summary raced the store (run 51130174284).
            IdeScenario.eventually("the rerun's process ended", 120.seconds) { !RunConsole.running(this) }
            IdeScenario.eventually("the Run button is ready again", describe = { explorer.state("Run") }) { explorer.isEnabled("Run") }
            assertEquals(stored, store.snapshot().filterKeys { it in stored }, "the full run's report and history entry are unchanged")
            val reports = store.reportsInOrder()
            assertEquals(2, reports.size, "the full run and the rerun: ${store.files()}")
            assertEquals(fullRun, reports.first())
            val rerunEntry = store.entryOf(reports.last())
            assertTrue(rerunEntry["subset"].asBoolean(), "the rerun is stored as a subset run: $rerunEntry")
            assertEquals("src/math.js", rerunEntry["target"].asText(), "the rerun tested the survivor's file")
            // The stored run makes the Explorer reload (tree rebuilt collapsed, Survivors list cleared), so both wait for it.
            IdeScenario.eventually("the shown scores and statuses unchanged", describe = { "rows: ${explorer.allRows()} before: $rowsBefore" }) { explorer.allRows() == rowsBefore }
            explorer.select("math.js")
            IdeScenario.eventually("the mutant still listed", describe = { "items: ${survivors.items()}" }) { survivors.items().any { it.contains("line 10 · Replaced age >= 18 with true") } }
            assertEquals("", FixtureCopy.gitStatus(project), "the fixture is clean")
        }
        FixtureCopy.delete(project)
    }
}
