package pl.rynasiewicz.mutationtesting.integration

import com.fasterxml.jackson.databind.JsonNode
import com.intellij.driver.sdk.invokeAction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** Results are carried over for an unchanged file and recomputed for a file with a Timeout, a changed source or changed tests (ADR 0030). */
class ReusedResultScenarioTest {
    private val fixtures: Path = Path.of(requireNotNull(System.getProperty("integration.fixtures.dir")) { "integration.fixtures.dir not set" })
    private val spaced = "src/with space/spaced.js"
    private val math = "src/math.js"

    private fun reusedFiles(entry: JsonNode): Set<String> = entry["reused"]?.properties()?.map { it.key }?.toSet().orEmpty()

    @Test
    fun `an unchanged file is reused, a Timeout, a source edit and a test edit each force a new test`() {
        val project = FixtureCopy.of("js-ts", fixtures)
        val store = RunStore(project)
        IdeScenario.run("reuse", project) {
            completeWizard()
            val explorer = Explorer(this)
            explorer.open()

            // A subtarget with no Timeout and a mutant in every file: the second run reuses everything and starts no adapter.
            assertTrue(explorer.runTarget("with space", project, store, 1), "the first run starts an adapter")
            val first = store.entryOf(store.reportsInOrder()[0])
            assertEquals(emptySet<String>(), reusedFiles(first), "the first run reuses nothing")
            val startedAgain = explorer.runTarget("with space", project, store, 2)
            val second = store.entryOf(store.reportsInOrder()[1])
            assertFalse(startedAgain, "an unchanged run starts no adapter")
            assertEquals(setOf(spaced), reusedFiles(second), "every file of the target is reused")
            assertEquals(first["runId"].asText(), second["reused"][spaced]["from"].asText(), "the origin is the previous run")

            // A file whose previous run holds a Timeout is tested again, however unchanged.
            explorer.runTarget("math.js", project, store, 3)
            explorer.runTarget("math.js", project, store, 4)
            val mathAgain = store.entryOf(store.reportsInOrder()[3])
            assertFalse(math in reusedFiles(mathAgain), "math.js holds a Timeout and is re-tested: ${reusedFiles(mathAgain)}")
            assertTrue(StoredReport(store.reportsInOrder()[2]).mutants().any { it.first == math && it.second["status"].asText() == "Timeout" }, "the run it would reuse from holds a Timeout in math.js (the STATUS reason)")

            // A source edit makes that file Outdated and tests it again.
            val source = project.resolve(spaced)
            Files.writeString(source, Files.readString(source) + "// edited by the scenario\n")
            invokeAction("Synchronize", now = false)
            explorer.refreshAndExpand()
            IdeScenario.eventually("spaced.js shown Outdated", describe = { "rows: ${explorer.allRows()}" }) { explorer.allRows().any { it.contains("spaced.js") && it.contains("Outdated") } }
            assertTrue(explorer.runTarget("with space", project, store, 5))
            val afterSource = store.entryOf(store.reportsInOrder()[4])
            assertFalse(spaced in reusedFiles(afterSource), "the edited file is re-tested: ${reusedFiles(afterSource)}")

            // A test edit tests every file of the target again and says why.
            val test = project.resolve("test/math.test.js")
            Files.writeString(test, Files.readString(test) + "// edited by the scenario\n")
            invokeAction("Synchronize", now = false)
            explorer.refreshAndExpand()
            IdeScenario.eventually("the Explorer says the tests changed", describe = { "rows: ${explorer.allRows()}" }) { explorer.allRows().any { it.contains("tests changed") } }
            assertTrue(explorer.runTarget("with space", project, store, 6))
            val afterTests = store.entryOf(store.reportsInOrder()[5])
            assertEquals(emptySet<String>(), reusedFiles(afterTests), "every file is re-tested after the tests changed")
        }
        FixtureCopy.delete(project)
    }
}
