package pl.rynasiewicz.mutationtesting.integration

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/** Rerun Failed in the Run window tests the files that held Survived or NoCoverage mutants and is no result and no reuse source. */
class RerunFailedScenarioTest {
    private val fixtures: Path = Path.of(requireNotNull(System.getProperty("integration.fixtures.dir")) { "integration.fixtures.dir not set" })

    @Test
    fun `Rerun Failed tests only the files with undetected mutants and its run is a subset`() {
        val project = FixtureCopy.of("js-ts", fixtures)
        // One file whose mutants are all detected, so Rerun Failed has a file to leave out.
        Files.writeString(project.resolve("src/solid.js"), "export function double(n) {\n  return n * 2;\n}\n")
        Files.writeString(
            project.resolve("test/solid.test.js"),
            "import { describe, it, expect } from 'vitest';\nimport { double } from '../src/solid.js';\n\ndescribe('solid', () => { it('doubles', () => { expect(double(4)).toBe(8); }); });\n",
        )
        FixtureCopy.commitAll(project, "solid file")
        val store = RunStore(project)
        IdeScenario.run("rerunfailed", project) {
            completeWizard()
            val explorer = Explorer(this)
            explorer.open()
            explorer.runSrc(store, 1)
            val baseline = store.reportsInOrder().single()
            val baselineId = store.entryOf(baseline)["runId"].asText()
            val full = StoredReport(baseline)
            val undetected = full.mutants().filter { (_, m) -> m["status"].asText() in setOf("Survived", "NoCoverage") }.map { it.first }.toSet()
            val detectedOnly = full.mutants().map { it.first }.toSet() - undetected
            assertEquals(setOf("src/solid.js"), detectedOnly, "solid.js is the one file with only detected mutants: $detectedOnly")

            RunConsole.rerunFailed(this)
            IdeScenario.eventually("the rerun stored", 300.seconds, describe = { "files: ${store.files()}" }) { store.reports().size == 2 && store.entries().size == 2 }
            val rerun = store.reportsInOrder()[1]
            val entry = store.entryOf(rerun)
            assertTrue(entry["subset"].asBoolean(), "a Rerun Failed run is stored as a subset")
            assertEquals(undetected, StoredReport(rerun).mutants().map { it.first }.toSet(), "exactly the files holding Survived or NoCoverage mutants were tested")
            assertTrue(StoredReport(rerun).mutants().none { it.first == "src/solid.js" }, "a file of Killed mutants only is not tested")

            // The next unchanged run takes its results from the real run, never from the subset.
            explorer.runSrc(store, 3)
            val reused = store.entryOf(store.reportsInOrder()[2])["reused"]
            assertTrue(reused != null && reused.size() > 0, "the unchanged run reuses files: $reused")
            assertFalse(reused.properties().any { it.value["from"].asText() == entry["runId"].asText() }, "the subset is no reuse source")
            for ((path, file) in reused.properties()) assertEquals(baselineId, file["from"].asText(), "$path comes from the full run")
        }
        FixtureCopy.delete(project)
    }
}
